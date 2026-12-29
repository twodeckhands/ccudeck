package io.github.twodeckhands.ccudeck.data

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An invented house for trying out the app without a CCU. It exists only in memory, obeys commands and forgets them
 * when the app ends. It has no access to the network. Its ids are far above those of a real CCU.
 */
class DemoCcu(private val isGerman: () -> Boolean, private val clock: () -> Long = System::currentTimeMillis) : Ccu {
	private val zone = ZoneId.systemDefault()
	private val started = clock()
	private val weather = DemoWeather(zone.rules.getOffset(Instant.ofEpochMilli(started)).totalSeconds)
	private val seconds get() = clock() / 1000

	/** When it was last this time of day. */
	private fun lastTime(hour: Int, minute: Int): Long {
		val now = Instant.ofEpochMilli(started).atZone(zone)
		val today = now.with(LocalTime.of(hour, minute))
		return (if (today < now) today else today.minusDays(1)).toInstant().toEpochMilli()
	}

	/** In the language the app has at the moment. */
	private inner class Name(private val german: String, private val english: String = german) {
		override fun toString() = if (isGerman()) german else english
	}

	/** A datapoint. [raw] is asked every time, so a value may change by itself. */
	private inner class Point(
		val name: String, val type: Int, val unit: String = "", val options: String = "", val operations: Int = READ,
		var raw: () -> String,
	) {
		/** In milliseconds; null if the value is always up to date. */
		var changed: Long? = null

		/** What a command does; normally the point just takes the new value. */
		var onWrite: (String) -> Unit = ::set

		fun set(value: String) {
			raw = { value }
			changed = clock()
		}
	}

	private var channelCount = 0

	private inner class Device(
		val name: Name, val model: String, val type: String, val points: List<Point>, number: Int = 1, val isUnreachable: Boolean = false,
	) {
		private val index = channelCount++
		val id = FIRST_CHANNEL + index * 100
		val address = "DEMO%06d:%d".format(Locale.ROOT, index + 1, number)
		val unreachId = id + 99

		fun idOf(point: Point) = id + 1 + points.indexOf(point)

		fun point(name: String) = points.first { it.name == name }
	}

	private fun flag(name: String, value: Boolean, operations: Int = READ) =
		Point(name, ValueType.BOOL, operations = operations) { "$value" }.also { it.changed = started - 47 * MINUTE }

	private fun choice(name: String, options: String, selected: Int) =
		Point(name, ValueType.INTEGER, options = options) { "$selected" }.also { it.changed = started - 95 * MINUTE }

	private fun decimal(name: String, unit: String, operations: Int = READ, value: () -> Double) =
		Point(name, ValueType.DOUBLE, unit, operations = operations) { text(value()) }

	private fun whole(name: String, unit: String, value: () -> Double) = Point(name, ValueType.INTEGER, unit) { "${value().toInt()}" }

	private fun text(value: Double) = "%.6f".format(Locale.ROOT, value)

	private fun switch(name: Name, on: Boolean, model: String = "HmIP-BSL", number: Int = 4) =
		Device(name, model, "SWITCH_VIRTUAL_RECEIVER", listOf(flag("STATE", on, READ_WRITE)), number)

	private fun dimmer(name: Name, level: Double) = Device(
		name, "HmIP-BDT", "DIMMER_VIRTUAL_RECEIVER",
		listOf(decimal("LEVEL", "100%", READ_WRITE) { level }.also { it.changed = started - 21 * MINUTE }), 4,
	)

	private fun contact(name: Name, isOpen: Boolean, hasLowBattery: Boolean = false) = Device(
		name, "HmIP-SWDO", "SHUTTER_CONTACT",
		listOf(choice("STATE", "CLOSED;OPEN", if (isOpen) 1 else 0), flag("LOW_BAT", hasLowBattery)),
	)

	private fun smokeDetector(name: Name) = Device(
		name, "HM-Sec-SD-2", "SMOKE_DETECTOR",
		listOf(flag("STATE", false), flag("LOWBAT", false), choice("ERROR_ALARM_TEST", "NO_ERROR;ALARM_TEST_FAILED", 0)),
	)

	/** Follows the heating programme unless a [fixed] temperature is set by hand. */
	private fun thermostat(name: Name, seed: Int, fixed: Double? = null, isOnWall: Boolean = false, isWindowOpen: Boolean = false): Device {
		var boostEnd = 0L
		val actual = decimal("ACTUAL_TEMPERATURE", "°C") { weather.roomTemperature(seconds, seed) - if (fixed == null) 0.0 else 2.0 }
		val target = decimal("SET_POINT_TEMPERATURE", "°C", READ_WRITE) { fixed ?: weather.targetTemperature(seconds) }
		val mode = choice("SET_POINT_MODE", "", if (fixed == null) 0 else 1)
		val boost = Point("BOOST_MODE", ValueType.BOOL, operations = READ_WRITE) { "${clock() < boostEnd}" }
		boost.onWrite = { boostEnd = if (it == "true") clock() + 5 * MINUTE else 0 }
		val control = Point("CONTROL_MODE", ValueType.INTEGER, operations = WRITE) { "" }
		control.onWrite = {
			boostEnd = 0
			mode.set(it)
			if (it == "0") target.raw = { text(weather.targetTemperature(seconds)) } else target.set(target.raw())
		}
		val window = choice("WINDOW_STATE", "CLOSED;OPEN", if (isWindowOpen) 1 else 0)
		val extra = if (isOnWall) whole("HUMIDITY", "%") { weather.roomHumidity(seconds) } else decimal("LEVEL", "100%") {
			if (clock() < boostEnd) 1.0 else ((target.raw().toDouble() - actual.raw().toDouble()) / 2).coerceIn(0.0, 1.0)
		}
		return Device(
			name, if (isOnWall) "HmIP-WTH-2" else "HmIP-eTRV-2", "HEATING_CLIMATECONTROL_TRANSCEIVER",
			listOf(actual, target, mode, boost, control, window, extra),
		)
	}

	/** Takes its time to get anywhere, like a real one. */
	private fun shutter(name: Name, level: Double): Device {
		var from = level
		var to = level
		var departure = started
		fun position(): Double {
			val way = (clock() - departure) / FULL_TRAVEL
			return if (to > from) minOf(to, from + way) else maxOf(to, from - way)
		}
		fun move(target: Double) {
			from = position()
			to = target
			departure = clock()
		}
		return Device(
			name, "HmIP-BROLL", "SHUTTER_VIRTUAL_RECEIVER",
			listOf(
				decimal("LEVEL", "100%", READ_WRITE, ::position).also { it.onWrite = { value -> move(value.toDouble()) } },
				Point("STOP", ValueType.BOOL, operations = WRITE) { "" }.also { it.onWrite = { move(position()) } },
				Point("ACTIVITY_STATE", ValueType.INTEGER, options = "UNKNOWN;UP;DOWN;STABLE") { if (position() == to) "3" else if (to > from) "1" else "2" },
				Point("PROCESS", ValueType.INTEGER, options = "STABLE;NOT_STABLE") { if (position() == to) "0" else "1" },
			),
			4,
		)
	}

	private val lights = listOf(
		switch(Name("Wohnzimmer Stehlampe", "Living room floor lamp"), true),
		dimmer(Name("Esszimmer Licht", "Dining room light"), 0.4),
		switch(Name("Küche Arbeitsplatte", "Kitchen worktop"), false),
		switch(Name("Flur Licht", "Hallway light"), false),
		dimmer(Name("Schlafzimmer Licht", "Bedroom light"), 0.0),
		switch(Name("Terrasse Licht", "Patio light"), true),
	)
	private val shutters = listOf(
		shutter(Name("Wohnzimmer Rollladen", "Living room blind"), 0.6),
		shutter(Name("Schlafzimmer Rollladen", "Bedroom blind"), 0.0),
		shutter(Name("Arbeitszimmer Rollladen", "Study blind"), 1.0),
	)
	private val livingRoom = thermostat(Name("Wohnzimmer Thermostat", "Living room thermostat"), 0, isOnWall = true)
	private val bathroom = thermostat(Name("Bad Heizkörper", "Bathroom radiator"), 1)
	private val bedroom = thermostat(Name("Schlafzimmer Heizkörper", "Bedroom radiator"), 2, fixed = 17.0)
	private val study = thermostat(Name("Arbeitszimmer Heizkörper", "Study radiator"), 3, isWindowOpen = true)
	private val bedroomWindow = contact(Name("Schlafzimmer Fenster", "Bedroom window"), isOpen = false, hasLowBattery = true)
	private val weatherStation = Device(
		Name("Wetterstation Garten", "Weather station garden"), "HmIP-SWO-PL", "WEATHER_TRANSMIT",
		listOf(
			decimal("ACTUAL_TEMPERATURE", "°C") { weather.outdoorTemperature(seconds) },
			whole("HUMIDITY", "%") { weather.outdoorHumidity(seconds) },
			Point("RAINING", ValueType.BOOL) { "${weather.rain(seconds) > 0}" },
			decimal("WIND_SPEED", "km/h") { weather.wind(seconds) },
			decimal("ILLUMINATION", "Lux") { weather.illumination(seconds) },
			decimal("RAIN_COUNTER", "mm") { 412.3 },
		),
	)
	private val gardenHouse = Device(
		Name("Gartenhaus Thermometer", "Garden shed thermometer"), "HmIP-STHO", "CLIMATE_TRANSCEIVER",
		listOf(
			decimal("ACTUAL_TEMPERATURE", "°C") { weather.outdoorTemperature((started - LOST) / 1000) + 2 },
			whole("HUMIDITY", "%") { weather.outdoorHumidity((started - LOST) / 1000) },
		).onEach { it.changed = started - LOST },
		isUnreachable = true,
	)
	private val washingMachine = switch(Name("Waschmaschine", "Washing machine"), true, "HmIP-PSM", 3)
	private val solarPanels = Device(
		Name("Solaranlage", "Solar panels"), "HmIP-ESI", "ENERGIE_METER_TRANSMITTER",
		listOf(
			decimal("POWER", "W") { weather.solarPower(seconds) },
			decimal("ENERGY_COUNTER", "Wh") { 14_250_000 + weather.solarPower(seconds) * (clock() - started) / 3_600_000 },
		),
	)

	private val categories = listOf(
		Name("Beleuchtung", "Lighting") to lights,
		Name("Heizung", "Heating") to listOf(livingRoom, bathroom, bedroom, study),
		Name("Fenster und Türen", "Windows and doors") to listOf(
			contact(Name("Haustür", "Front door"), isOpen = false),
			contact(Name("Küche Fenster", "Kitchen window"), isOpen = false),
			Device(Name("Bad Fenstergriff", "Bathroom window handle"), "HmIP-SRH", "ROTARY_HANDLE_TRANSCEIVER", listOf(choice("STATE", "CLOSED;TILTED;OPEN", 1))),
			contact(Name("Arbeitszimmer Fenster", "Study window"), isOpen = true),
			bedroomWindow,
		),
		Name("Rollläden", "Blinds") to shutters,
		Name("Sicherheit", "Security") to listOf(
			smokeDetector(Name("Flur Rauchmelder", "Hallway smoke detector")),
			smokeDetector(Name("Schlafzimmer Rauchmelder", "Bedroom smoke detector")),
			Device(
				Name("Eingang Bewegungsmelder", "Entrance motion detector"), "HmIP-SMO", "MOTIONDETECTOR_TRANSCEIVER",
				listOf(
					Point("MOTION", ValueType.BOOL) { "${weather.noise(seconds, 2 * 60, 7) > 0.7}" },
					decimal("ILLUMINATION", "") { weather.illumination(seconds) / 12 },
					flag("MOTION_DETECTION_ACTIVE", true, READ_WRITE),
				),
			),
		),
		Name("Wetter", "Weather") to listOf(weatherStation, gardenHouse),
		Name("Energie", "Energy") to listOf(
			solarPanels,
			washingMachine,
			Device(
				Name("Waschmaschine Verbrauch", "Washing machine consumption"), "HmIP-PSM", "ENERGIE_METER_TRANSMITTER",
				listOf(
					decimal("POWER", "W") { if (washingMachine.point("STATE").raw() == "true") 80 + 1900 * weather.noise(seconds, 15 * 60, 8) else 0.0 },
					decimal("ENERGY_COUNTER", "Wh") { 86_400.0 },
				),
				6,
			),
		),
	)
	private val devices = categories.flatMap { it.second }
	private val points = devices.flatMap { device -> device.points.map { device.idOf(it) to it } }.toMap()

	private inner class DemoVariable(
		val id: Int, val name: Name, val kind: VariableKind, val description: Name = Name(""), val unit: String = "", val min: Double? = null, val max: Double? = null,
		val options: Name = Name(""), val isInternal: Boolean = false, private val age: Long = 2 * HOUR, private var raw: () -> String,
	) {
		var changed = started - age
			private set
		val value get() = raw()

		fun set(value: String) {
			raw = { value }
			changed = clock()
		}
	}

	private val parcelBox: DemoVariable =
		DemoVariable(FIRST_VARIABLE, Name("Paketbox", "Parcel box"), VariableKind.Alarm, options = Name("leer;Paket ist da", "empty;Parcel has arrived"), age = HOUR) { "true" }

	/** A service message. Those about an ongoing state cannot be confirmed. */
	private inner class Fault(val id: Int, val device: Device, val reason: String, val since: Long, val canConfirm: Boolean)

	private val faults = mutableListOf(
		Fault(FIRST_FAULT, gardenHouse, "UNREACH", started - LOST + 2 * HOUR, canConfirm = false),
		Fault(FIRST_FAULT + 1, gardenHouse, "STICKY_UNREACH", started - LOST + 2 * HOUR, canConfirm = true),
		Fault(FIRST_FAULT + 2, bedroomWindow, "LOW_BAT", started - 50 * HOUR, canConfirm = false),
	)
	private val variables: List<DemoVariable> = listOf(
		parcelBox,
		DemoVariable(
			FIRST_VARIABLE + 1, Name("\${sysVarPresence}"), VariableKind.Logic, options = Name("\${sysVarPresenceNotPresent};\${sysVarPresencePresent}"), age = 4 * HOUR,
		) { "true" },
		DemoVariable(FIRST_VARIABLE + 2, Name("Betriebsart", "House mode"), VariableKind.Choice, options = Name("Zuhause;Unterwegs;Urlaub", "At home;Away;Holiday"), age = 90 * HOUR) { "0" },
		DemoVariable(
			FIRST_VARIABLE + 3, Name("Urlaubstemperatur", "Holiday temperature"), VariableKind.Number,
			Name("Zieltemperatur, solange niemand zu Hause ist", "Target temperature while nobody is at home"), "°C", 5.0, 25.0, age = 700 * HOUR,
		) { "16.000000" },
		DemoVariable(FIRST_VARIABLE + 4, Name("Notiz", "Note"), VariableKind.Text, age = 20 * HOUR) { "${Name("Blumen gießen", "Water the plants")}" },
		DemoVariable(Variable.ALARM_COUNT, Name("\${sysVarAlarmMessages}"), VariableKind.Number, isInternal = true) { text(alarms().size.toDouble()) },
		DemoVariable(Variable.SERVICE_COUNT, Name("\${sysVarServiceMessages}"), VariableKind.Number, isInternal = true) { text(faults.size.toDouble()) },
	)

	/** [run] is what starting it does to the house. */
	private inner class DemoProgram(
		val name: Name, val description: Name, var isActive: Boolean, var lastRun: Long?, val isInternal: Boolean = false, val run: () -> Unit,
	)

	private fun setAll(devices: List<Device>, level: Double) {
		for (device in devices) device.points[0].let { it.onWrite(if (it.type == ValueType.BOOL) "${level > 0}" else text(level)) }
	}

	private val programs = listOf(
		DemoProgram(Name("Alles aus", "All lights off"), Name("Schaltet alle Lampen aus.", "Switches off all lamps."), true, lastTime(23, 45)) {
			setAll(lights, 0.0)
		},
		DemoProgram(Name("Guten Morgen", "Good morning"), Name("Öffnet alle Rollläden.", "Opens all blinds."), true, lastTime(6, 30)) {
			setAll(shutters, 1.0)
		},
		DemoProgram(
			Name("Gute Nacht", "Good night"), Name("Schaltet alle Lampen aus und schließt die Rollläden.", "Switches off all lamps and closes the blinds."),
			false, lastTime(22, 50),
		) {
			setAll(lights, 0.0)
			setAll(shutters, 0.0)
		},
		DemoProgram(
			Name("Terrasse bei Dämmerung", "Patio light at dusk"), Name("Schaltet das Licht auf der Terrasse ein.", "Switches on the light on the patio."),
			true, lastTime(17, 10),
		) { setAll(listOf(lights.last()), 1.0) },
		DemoProgram(Name("Paketbox geleert", "Parcel box emptied"), Name(""), true, null, isInternal = true) { parcelBox.set("false") },
	)

	/** One line or column of a diagram. */
	private inner class Source(val device: Device, val parameter: String, val isCounter: Boolean = false, val value: (Long) -> Double)

	private inner class DemoDiagram(val name: Name, val sources: List<Source>) {
		fun column(source: Source) = "${source.device.address}_${sources.indexOf(source) + 1}"
	}

	private val diagrams = listOf(
		DemoDiagram(
			Name("Wohnzimmer", "Living room"),
			listOf(
				Source(livingRoom, "ACTUAL_TEMPERATURE") { weather.roomTemperature(it) },
				Source(livingRoom, "SET_POINT_TEMPERATURE", value = weather::targetTemperature),
				Source(livingRoom, "HUMIDITY", value = weather::roomHumidity),
			),
		),
		DemoDiagram(
			Name("Wetter", "Weather"),
			listOf(
				Source(weatherStation, "ACTUAL_TEMPERATURE", value = weather::outdoorTemperature),
				Source(weatherStation, "HUMIDITY", value = weather::outdoorHumidity),
				Source(weatherStation, "RAIN_COUNTER", isCounter = true) { weather.rain(it) / 3600 },
			),
		),
		DemoDiagram(
			Name("Solaranlage", "Solar panels"),
			listOf(
				Source(solarPanels, "POWER", value = weather::solarPower),
				Source(solarPanels, "ENERGY_COUNTER", isCounter = true) { weather.solarPower(it) / 3600 },
			),
		),
	).withIndex().associate { (index, diagram) -> FIRST_DIAGRAM + index to diagram }

	override suspend fun inventoryText(): String = buildString {
		categories.forEachIndexed { index, (name, devices) -> appendLine("F\t${FIRST_CATEGORY + index}\t$name\t${devices.joinToString("\t") { "${it.id}" }}") }
		for (d in devices) {
			appendLine("C\t${d.id}\t${d.name}\t${d.address}\t${d.type}\t${d.model}\t${d.name}\t${d.unreachId}")
			for (p in d.points) appendLine("P\t${d.idOf(p)}\t${d.id}\tHmIP-RF.${d.address}.${p.name}\t${p.type}\t${p.operations}\t${p.unit}\t${p.options}")
		}
		append("END")
	}

	override suspend fun values(ids: Collection<Int>): Map<Int, DpValue> {
		val unreachable = devices.associate { it.unreachId to it.isUnreachable }
		return ids.mapNotNull { id ->
			val point = points[id]
			val raw = point?.raw?.invoke() ?: unreachable[id]?.toString() ?: variables.firstOrNull { it.id == id }?.value
			raw?.let { id to DpValue(it, time(point?.changed ?: clock())) }
		}.toMap()
	}

	override suspend fun send(commands: List<Command>) {
		for (command in commands) {
			val point = points[command.datapointId]?.takeIf { it.operations and WRITE != 0 }
			val variable = variables.firstOrNull { it.id == command.datapointId && !it.isInternal }
			when {
				point != null -> point.onWrite(command.value.raw)
				variable != null -> variable.set(command.value.raw)
				else -> throw CcuException(CcuError.CommandRejected)
			}
		}
	}

	override suspend fun programs(): List<Program> = programs.mapIndexed { index, p ->
		Program(FIRST_PROGRAM + index, "${p.name}", "${p.description}", p.isActive, p.isInternal, p.lastRun?.let(::time))
	}

	private fun program(id: Int) = programs.getOrNull(id - FIRST_PROGRAM) ?: throw CcuException(CcuError.CommandRejected)

	override suspend fun runProgram(id: Int) = program(id).let {
		it.lastRun = clock()
		it.run()
	}

	override suspend fun setProgramActive(id: Int, active: Boolean) {
		program(id).isActive = active
	}

	override suspend fun variables(): List<Variable> = variables.map {
		Variable(
			it.id, "${it.name}", "${it.description}", it.kind, it.value, isCut = false, it.unit, it.min, it.max,
			"${it.options}".split(';').filter(String::isNotEmpty), time(it.changed), it.isInternal, isEditable = !it.isInternal,
		)
	}

	private fun alarms(): List<DemoVariable> = variables.filter { it.kind == VariableKind.Alarm && it.value == "true" }

	override suspend fun messages(): List<Message> =
		alarms().map { Message(it.id, isAlarm = true, "${it.name}", "${it.options}".substringAfter(';'), "", time(it.changed), canConfirm = true) } +
			faults.sortedByDescending { it.since }.map { Message(it.id, isAlarm = false, "${it.device.name}", it.reason, "", time(it.since), it.canConfirm) }

	override suspend fun confirm(messageIds: Collection<Int>) {
		faults.removeAll { it.canConfirm && it.id in messageIds }
		alarms().filter { it.id in messageIds }.forEach { it.set("false") }
	}

	override suspend fun diagramLines(): List<String> = diagrams.flatMap { (id, diagram) ->
		val sources = diagram.sources.joinToString(";") { "${diagram.column(it).replace(":", "\\:")},${it.device.address.substringBefore(':')},${it.parameter},0,#000000" }
		listOf("$id.dic:Name=${diagram.name}", "$id.dic:DataSources=$sources") + diagram.sources.map {
			val point = it.device.point(it.parameter)
			"N\t${it.device.address}.${it.parameter}\t${point.type}\t${point.unit}\t${it.device.name}"
		}
	}

	override suspend fun recording(diagramId: Int): Recording {
		val diagram = diagrams[diagramId] ?: throw CcuException(CcuError.NoRecording)
		val now = seconds
		return withContext(Dispatchers.Default) { DemoWeather.record(diagram.sources.map { Recording.Column(diagram.column(it), it.isCounter) to it.value }, now) }
	}

	private fun time(millis: Long): String = CCU_TIME.format(Instant.ofEpochMilli(millis).atZone(zone))

	private companion object {
		const val READ = 5
		const val WRITE = 2
		const val READ_WRITE = 7
		const val MINUTE = 60_000L
		const val HOUR = 60 * MINUTE

		/** How long ago the garden shed was last heard of. */
		const val LOST = 28 * HOUR

		/** Milliseconds a blind takes from one end to the other. */
		const val FULL_TRAVEL = 20_000.0
		const val FIRST_CATEGORY = 9_000_000
		const val FIRST_CHANNEL = 9_100_000
		const val FIRST_PROGRAM = 9_200_000
		const val FIRST_VARIABLE = 9_300_000
		const val FIRST_FAULT = 9_400_000
		const val FIRST_DIAGRAM = 9_500_000
		val CCU_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
	}
}
