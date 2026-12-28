package app.ccudeck.data

import java.util.Locale

/** A value to write. Only typed values can end up in a script, never free text. */
sealed interface RegaValue {
	val literal: String

	data class Flag(val value: Boolean) : RegaValue {
		override val literal get() = value.toString()
	}

	data class Whole(val value: Int) : RegaValue {
		override val literal get() = value.toString()
	}

	data class Decimal(val value: Double) : RegaValue {
		override val literal: String get() = String.format(Locale.ROOT, "%.3f", value)
	}
}

data class Command(
	val datapointId: Int,
	val value: RegaValue,
	/** Show the new value at once; not for covers, which take a while to get there. */
	val showImmediately: Boolean = true,
)

enum class HeatingMode { Auto, Manual, Boost }

/** What the user can operate on a channel, derived from its writable datapoints. */
sealed interface Control {
	data class Toggle(val state: Datapoint) : Control {
		fun set(on: Boolean) = Command(state.id, RegaValue.Flag(on))
	}

	data class Dimmer(val level: Datapoint) : Control {
		fun set(fraction: Double) = Command(level.id, RegaValue.Decimal(fraction.coerceIn(0.0, 1.0)))
	}

	data class Cover(val level: Datapoint, private val stop: Datapoint?) : Control {
		val canStop get() = stop != null

		fun set(fraction: Double) = Command(level.id, RegaValue.Decimal(fraction.coerceIn(0.0, 1.0)), showImmediately = false)

		fun stop() = stop?.let { Command(it.id, RegaValue.Flag(true), showImmediately = false) }
	}

	data class Thermostat(val target: Datapoint, private val channel: Channel) : Control {
		fun set(celsius: Double) = Command(target.id, RegaValue.Decimal(celsius.coerceIn(MIN, MAX)))

		/** Classic devices have one write-only datapoint per mode, HmIP devices a common CONTROL_MODE. */
		fun mode(mode: HeatingMode, currentTarget: Double): Command? = when (mode) {
			HeatingMode.Auto -> command("AUTO_MODE", RegaValue.Flag(true)) ?: command("CONTROL_MODE", RegaValue.Whole(0))
			HeatingMode.Manual -> command("MANU_MODE", RegaValue.Decimal(currentTarget)) ?: command("CONTROL_MODE", RegaValue.Whole(1))
			HeatingMode.Boost -> command("BOOST_MODE", RegaValue.Flag(true))
		}

		private fun command(name: String, value: RegaValue): Command? =
			channel.datapoint(name)?.takeIf { it.isWritable }?.let { Command(it.id, value, showImmediately = false) }

		companion object {
			const val MIN = 4.5
			const val MAX = 30.5
			const val STEP = 0.5
		}
	}

	companion object {
		fun of(channel: Channel): Control? {
			fun writable(name: String) = channel.datapoint(name)?.takeIf { it.isWritable && !it.isSystemVariable }
			val type = channel.type
			(writable("SET_POINT_TEMPERATURE") ?: writable("SET_TEMPERATURE"))?.let { return Thermostat(it, channel) }
			val level = writable("LEVEL")
			return when {
				level != null && "DIMMER" in type -> Dimmer(level)
				level != null && (type == "BLIND" || type.startsWith("BLIND_VIRTUAL") || type.startsWith("SHUTTER_VIRTUAL")) ->
					Cover(level, writable("STOP"))
				type.startsWith("SWITCH") -> writable("STATE")?.let(::Toggle)
				else -> null
			}
		}
	}
}
