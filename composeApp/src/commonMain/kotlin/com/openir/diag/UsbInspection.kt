package com.openir.diag

import com.openir.device.CameraDeviceProfile
import com.openir.device.CameraDriverRegistry
import com.openir.device.CameraStatus
import com.openir.device.ConnectedCameraDetails
import com.openir.device.sanitizeUsbSerial

/** Platform-neutral snapshot of one attached USB device (Settings → Diagnostics → USB IR Camera Info). */
class UsbEndpointInfo(val address: Int, val directionIn: Boolean, val type: String, val maxPacketSize: Int, val interval: Int)

class UsbInterfaceInfo(
    val id: Int, val alternateSetting: Int,
    val interfaceClass: Int, val interfaceSubclass: Int, val interfaceProtocol: Int,
    val name: String?, val endpoints: List<UsbEndpointInfo>,
)

class UsbConfigInfo(val id: Int, val name: String?, val maxPowerMa: Int, val interfaces: List<UsbInterfaceInfo>)

/**
 * The serial number is not part of a plain scan: it is filled in on demand from [UsbInspector.serialNumber]
 * (sanitized by [withSerial]) for the USB IR Camera Info cards and exports.
 */
class UsbDeviceInfo(
    val deviceName: String,
    val vendorId: Int, val productId: Int,
    val productName: String?, val manufacturerName: String?, val version: String?,
    val deviceClass: Int, val deviceSubclass: Int, val deviceProtocol: Int,
    val hasPermission: Boolean,
    val configurations: List<UsbConfigInfo>,
    /** Raw descriptor blob; only filled for the exported report and only when permission is granted. */
    val rawDescriptors: ByteArray? = null,
    /** Only filled for the exported report (see [UsbInspector.serialNumber]). */
    val serialNumber: String? = null,
) {
    fun withRaw(raw: ByteArray?) = UsbDeviceInfo(
        deviceName, vendorId, productId, productName, manufacturerName, version,
        deviceClass, deviceSubclass, deviceProtocol, hasPermission, configurations, raw, serialNumber,
    )
    fun withSerial(serial: String?) = UsbDeviceInfo(
        deviceName, vendorId, productId, productName, manufacturerName, version,
        deviceClass, deviceSubclass, deviceProtocol, hasPermission, configurations, rawDescriptors, sanitizeUsbSerial(serial),
    )
    val allInterfaces: List<UsbInterfaceInfo> get() = configurations.flatMap { it.interfaces }
    val title: String get() = listOfNotNull(productName?.takeIf { it.isNotBlank() }, manufacturerName?.takeIf { it.isNotBlank() })
        .joinToString(" · ").ifEmpty { "Unknown USB Device" }
    val vidPid: String get() = "${hex4(vendorId)}:${hex4(productId)}"
}

/** Platform access to the attached USB devices (Android `UsbManager`, desktop libusb). */
interface UsbInspector {
    /** False when the platform cannot enumerate USB devices at all (e.g. libusb failed to load). */
    val liveInspection: Boolean
    /** True when [requestPermission] can show an OS permission prompt (Android); desktop has none. */
    val permissionPrompt: Boolean get() = true
    /** True when [share] can open a system share sheet. */
    val canShare: Boolean
    /** Platform line for the report, e.g. "FEATURE_USB_HOST: true". */
    fun hostSupportLine(): String
    fun scan(): List<UsbDeviceInfo>
    /** Asks the OS for permission to [device]; [onDone] gets the outcome (on the main thread). */
    fun requestPermission(device: UsbDeviceInfo, onDone: (Boolean) -> Unit)
    /** Calls [onChange] on USB attach / detach (and permission results) until the returned disposer runs. */
    fun watch(onChange: () -> Unit): () -> Unit
    /** Cached raw descriptor bytes of a permitted device (never touches the camera stream). */
    fun rawDescriptors(device: UsbDeviceInfo): ByteArray?
    /** Serial number string of a permitted device, read only while exporting. Null when unavailable. */
    fun serialNumber(device: UsbDeviceInfo): String? = null
    /** Opens the share sheet with [bytes] attached as [fileName]. Returns an error message, or null on success. */
    fun share(fileName: String, bytes: ByteArray, subject: String): String?
}

fun hex2(v: Int) = "0x" + (v and 0xFF).toString(16).uppercase().padStart(2, '0')
fun hex4(v: Int) = "0x" + (v and 0xFFFF).toString(16).uppercase().padStart(4, '0')

private const val CLASS_HID = 0x03
private const val CLASS_STORAGE = 0x08
private const val CLASS_HUB = 0x09
private const val CLASS_VIDEO = 0x0E
private const val CLASS_VENDOR = 0xFF

fun matchedProfile(d: UsbDeviceInfo): CameraDeviceProfile? = CameraDriverRegistry.Default.profileFor(d.vendorId, d.productId)

/** OpenIR match badge text. */
fun matchBadge(d: UsbDeviceInfo): String {
    matchedProfile(d)?.let { return it.displayName }
    val classes = d.allInterfaces.map { it.interfaceClass }.ifEmpty { listOf(d.deviceClass) }
    if (classes.any { it == CLASS_VIDEO || it == CLASS_VENDOR }) return "Unrecognized IR Camera"
    if (classes.all { it == CLASS_STORAGE || it == CLASS_HID || it == CLASS_HUB }) return "Not an IR Camera (Storage/HID/Hub)"
    return "Unrecognized USB Device"
}

/** Current driver state for [d], from the live camera status; "No driver" when no profile matches. */
fun driverState(d: UsbDeviceInfo, status: CameraStatus, lastError: String?): String {
    val p = matchedProfile(d) ?: return "No driver for this device"
    val s = when (status) {
        is CameraStatus.Live -> if (status.profile.id == p.id) "Streaming" else "Idle"
        is CameraStatus.Connecting -> if (status.profile.id == p.id) "Connecting…" else "Idle"
        is CameraStatus.Demo -> "Idle (Demo Mode)"
        CameraStatus.Idle, CameraStatus.Starting -> "Idle"
    }
    return if (lastError.isNullOrBlank()) s else "$s · last error: $lastError"
}

fun hexDump(bytes: ByteArray): String = bytes.toList().chunked(16).withIndex().joinToString("\n") { (row, chunk) ->
    (row * 16).toString(16).uppercase().padStart(4, '0') + ": " + chunk.joinToString(" ") { (it.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0') }
}

private fun bcd(v: Int) = "${(v shr 8) and 0xFF}.${(v and 0xFF).toString(16).padStart(2, '0')}"

/** UVC frame interval (100 ns units) as "NN fps (interval)". */
private fun fpsOf(interval: Long): String = if (interval <= 0) "n/a" else "${(10_000_000.0 / interval * 10).toLong() / 10.0} fps ($interval)"

/** Decodes the 18-byte USB device descriptor at the start of [raw]; null when it is too short or not a device descriptor. */
fun decodeDeviceDescriptor(raw: ByteArray?): List<String>? {
    if (raw == null || raw.size < 18 || (raw[1].toInt() and 0xFF) != 0x01) return null
    fun u8(o: Int) = raw[o].toInt() and 0xFF
    fun u16(o: Int) = u8(o) or (u8(o + 1) shl 8)
    return listOf(
        "bcdUSB: ${bcd(u16(2))}",
        "bDeviceClass/SubClass/Protocol: ${hex2(u8(4))} / ${hex2(u8(5))} / ${hex2(u8(6))}",
        "bMaxPacketSize0: ${u8(7)}",
        "bcdDevice: ${bcd(u16(12))}",
        "bNumConfigurations: ${u8(17)}",
    )
}

private fun guid(b: ByteArray, at: Int): String {
    fun h(i: Int) = (b[at + i].toInt() and 0xFF).toString(16).padStart(2, '0')
    // UVC stores the GUID in USB little-endian layout for the first three fields.
    return "${h(3)}${h(2)}${h(1)}${h(0)}-${h(5)}${h(4)}-${h(7)}${h(6)}-${h(8)}${h(9)}-${(10..15).joinToString("") { h(it) }}"
}

/**
 * Basic descriptor summary: descriptor type counts, UVC frame sizes and Extension Unit GUIDs.
 * Tolerant of truncated or malformed data (stops at the first bad length).
 */
fun summarizeDescriptors(raw: ByteArray): List<String> {
    val types = linkedMapOf<Int, Int>()
    val frames = mutableListOf<String>()
    val extUnits = mutableListOf<String>()
    val uvcLines = mutableListOf<String>()
    var itfClass = -1; var itfSub = -1; var itfId = -1; var itfAlt = 0
    var format = ""
    var i = 0
    while (i + 2 <= raw.size) {
        val len = raw[i].toInt() and 0xFF
        if (len < 2 || i + len > raw.size) break
        val type = raw[i + 1].toInt() and 0xFF
        types[type] = (types[type] ?: 0) + 1
        fun u8(o: Int) = if (o < len) raw[i + o].toInt() and 0xFF else 0 // never reads past this descriptor
        fun u16(o: Int) = u8(o) or (u8(o + 1) shl 8)
        fun u32(o: Int) = u16(o).toLong() or (u16(o + 2).toLong() shl 16)
        fun intervals(from: Int, count: Int) = (0 until count).filter { from + 4 * it + 4 <= len }.joinToString(", ") { fpsOf(u32(from + 4 * it)) }
        when {
            type == 0x04 && len >= 9 -> { itfId = u8(2); itfAlt = u8(3); itfClass = u8(5); itfSub = u8(6) }
            type == 0x24 && itfClass == CLASS_VIDEO && len >= 4 -> {
                val sub = u8(2)
                if (itfSub == 1 && sub == 0x01 && len >= 5) uvcLines += "interface $itfId VideoControl header: UVC ${bcd(u16(3))}"
                if (itfSub == 1 && sub == 0x06 && len >= 20) extUnits += "interface $itfId unit ${u8(3)} GUID {${guid(raw, i + 4)}}"
                if (itfSub == 2 && ((sub == 0x06 && len >= 11) || (sub in intArrayOf(0x04, 0x10) && len >= 22))) {
                    format = when (sub) { 0x04 -> "uncompressed"; 0x06 -> "MJPEG"; else -> "frame-based" }
                    val pix = if (sub == 0x06) "MJPEG" else "{${guid(raw, i + 5)}} ${u8(21)} bpp"
                    uvcLines += "interface $itfId alt $itfAlt format #${u8(3)} ($format): pixel format $pix, ${u8(4)} frame size(s)"
                }
                if (itfSub == 2 && len >= 26 && sub in intArrayOf(0x05, 0x07, 0x11)) {
                    val kind = when (sub) { 0x05 -> "uncompressed"; 0x07 -> "MJPEG"; else -> "frame-based" }
                    val typeAt = if (sub == 0x11) 21 else 25
                    val defAt = if (sub == 0x11) 17 else 21
                    val n = u8(typeAt)
                    val base = if (sub == 0x11) 26 else typeAt + 1
                    val iv = if (n == 0) "range ${fpsOf(u32(base))}..${fpsOf(u32(base + 4))}" else intervals(base, n)
                    frames += "interface $itfId $kind frame #${u8(3)}: ${u16(5)}x${u16(7)}, default ${fpsOf(u32(defAt))}, intervals: $iv"
                } else if (itfSub == 2 && len >= 9 && sub in intArrayOf(0x05, 0x07, 0x11)) {
                    val kind = when (sub) { 0x05 -> "uncompressed"; 0x07 -> "MJPEG"; else -> "frame-based" }
                    frames += "interface $itfId $kind frame #${u8(3)}: ${u16(5)}x${u16(7)}"
                }
            }
        }
        i += len
    }
    val names = mapOf(0x01 to "device", 0x02 to "configuration", 0x04 to "interface", 0x05 to "endpoint", 0x0B to "interface association", 0x24 to "class-specific interface", 0x25 to "class-specific endpoint")
    return buildList {
        add("Descriptor types: " + types.entries.joinToString(", ") { (t, n) -> "${hex2(t)}${names[t]?.let { " ($it)" } ?: ""} x$n" })
        add("UVC headers / formats: " + if (uvcLines.isEmpty()) "none" else "")
        uvcLines.forEach { add("  $it") }
        add("UVC frame descriptors: " + if (frames.isEmpty()) "none" else "")
        frames.forEach { add("  $it") }
        add("UVC Extension Units: " + if (extUnits.isEmpty()) "none" else "")
        extUnits.forEach { add("  $it") }
    }
}

fun describeInterface(i: UsbInterfaceInfo) =
    "Interface ${i.id} alt ${i.alternateSetting} class ${hex2(i.interfaceClass)} / ${hex2(i.interfaceSubclass)} / ${hex2(i.interfaceProtocol)}" + (i.name?.let { " \"$it\"" } ?: "")

fun describeEndpoint(e: UsbEndpointInfo) =
    "Endpoint ${hex2(e.address)} ${if (e.directionIn) "IN" else "OUT"} ${e.type} maxPacket=${e.maxPacketSize} interval=${e.interval}"

/** Complete plain-text report. [environment] is the standard log header; the sanitized serial number is included when readable. */
fun buildUsbReport(
    environment: List<String>, hostLine: String, liveInspection: Boolean,
    devices: List<UsbDeviceInfo>, status: CameraStatus, lastError: String?,
    reportedMakeModel: String? = null,
    /** Live camera details; when given, the matching device lists the camera firmware (driver value or `bcdDevice` fallback). */
    cameraDetails: ConnectedCameraDetails? = null,
): String = buildString {
    environment.forEach { appendLine(it) }
    appendLine(hostLine)
    appendLine()
    if (reportedMakeModel != null) {
        appendLine("--- USER REPORTED CAMERA ---")
        appendLine("Reported Make & Model: ${reportedMakeModel.trim()}")
        appendLine("----------------------------")
        appendLine()
    }
    appendLine("=== USB IR Camera Info ===")
    if (!liveInspection) {
        appendLine("Live USB inspection is not available on this platform; this is an environment-only report.")
    } else if (devices.isEmpty()) {
        appendLine("No USB IR camera detected — no USB devices attached.")
    }
    devices.forEachIndexed { n, d ->
        appendLine()
        appendLine("--- Device ${n + 1}: ${d.title} ---")
        appendLine("VID:PID ${d.vidPid}")
        appendLine("VID ${hex4(d.vendorId)}  PID ${hex4(d.productId)}")
        appendLine("Manufacturer: ${d.manufacturerName ?: "unavailable"}")
        appendLine("Product: ${d.productName ?: "unavailable"}")
        appendLine("Serial: ${d.serialNumber ?: "unavailable"}")
        appendLine("Version (bcdDevice): ${d.version ?: "unknown"}")
        cameraDetails?.takeIf { it.vendorId == d.vendorId && it.productId == d.productId }?.let {
            appendLine("Camera firmware: ${it.firmwareVersion ?: d.version?.let { v -> "$v (USB)" } ?: "unknown"}")
        }
        appendLine("Device class/subclass/protocol: ${hex2(d.deviceClass)} / ${hex2(d.deviceSubclass)} / ${hex2(d.deviceProtocol)}")
        decodeDeviceDescriptor(d.rawDescriptors)?.let { l -> appendLine("Device descriptor:"); l.forEach { appendLine("  $it") } }
            ?: appendLine("bcdUSB / bMaxPacketSize0: unavailable (needs the raw device descriptor)")
        appendLine("OpenIR match: ${matchBadge(d)}")
        appendLine("CameraDriverRegistry: " + (matchedProfile(d)?.let { "matching driver found (${it.displayName}, profile ${it.id})" } ?: "no matching driver; device is unrecognized"))
        appendLine("Permission granted: ${d.hasPermission}")
        appendLine("Driver state: ${driverState(d, status, lastError)}")
        d.configurations.forEach { c ->
            appendLine("Configuration ${c.id}${c.name?.let { " \"$it\"" } ?: ""} maxPower=${c.maxPowerMa}mA")
            c.interfaces.forEach { itf ->
                appendLine("  ${describeInterface(itf)}")
                itf.endpoints.forEach { appendLine("    ${describeEndpoint(it)}") }
            }
        }
        if (d.hasPermission) {
            appendLine()
            val raw = d.rawDescriptors
            if (raw == null) appendLine("Raw descriptors: unavailable")
            else {
                appendLine("Raw descriptors (${raw.size} bytes):")
                appendLine(hexDump(raw))
                summarizeDescriptors(raw).forEach { appendLine(it) }
            }
        } else appendLine("Raw descriptors: skipped (USB permission not granted or device could not be opened)")
    }
    appendLine()
    appendLine("=== Candidate CameraDeviceProfile Summary ===")
    if (devices.isEmpty()) appendLine("No devices to summarize.")
    devices.forEach { d ->
        val p = matchedProfile(d)
        if (p != null) {
            appendLine("${d.vidPid}: matches ${p.displayName} (${p.width}x${p.height} @ ${p.nativeFps} Hz, gains ${p.gainModes.joinToString { it.label }}, shutter=${p.capabilities.manualShutter})")
        } else {
            val bulkIn = d.allInterfaces.flatMap { itf -> itf.endpoints.filter { it.directionIn && it.type == "BULK" }.map { itf.id to it } }
            val video = d.allInterfaces.any { it.interfaceClass == CLASS_VIDEO }
            val vendor = d.allInterfaces.any { it.interfaceClass == CLASS_VENDOR }
            appendLine("${d.vidPid}: ${matchBadge(d)}; VID=${hex4(d.vendorId)} PID=${hex4(d.productId)}; UVC video interface=$video; vendor-specific interface=$vendor")
            appendLine("  Bulk IN endpoints: " + if (bulkIn.isEmpty()) "none" else bulkIn.joinToString { (id, e) -> "iface $id ${hex2(e.address)} (maxPacket ${e.maxPacketSize})" })
            appendLine("  A new camera needs its own ThermalCameraDriver + CameraDeviceProfile (sensor size, frame rate, raw-to-Celsius equation).")
        }
    }
}

/**
 * Compact report for a USB imaging device that no registered driver recognises, so its protocol can be captured easily.
 * Contains no serial number and no personal data. [environment] is the standard log header.
 */
fun buildUnknownDeviceReport(device: com.openir.device.UsbDeviceDescriptor, environment: List<String>, registered: List<CameraDeviceProfile>): String = buildString {
    environment.forEach { appendLine(it) }
    appendLine()
    appendLine("=== Unrecognized USB imaging device ===")
    appendLine("VID:PID ${device.vidPid}")
    appendLine("Name: ${device.displayName}")
    appendLine("Interface classes: " + if (device.interfaceClasses.isEmpty()) "unknown" else device.interfaceClasses.sorted().joinToString { hex2(it) + classLabel(it) })
    appendLine("OpenIR match: none (no driver in CameraDriverRegistry matches this VID:PID)")
    appendLine("Registered cameras: " + registered.joinToString { "${it.displayName} ${hex4(it.vendorId)}:${hex4(it.productId)}" })
    appendLine()
    appendLine("A new camera needs its own ThermalCameraDriver + CameraDeviceProfile (sensor size, frame rate, raw-to-Celsius equation).")
    appendLine("Please also attach the full report from Settings > Diagnostics > USB IR Camera Info and the camera's make and model.")
}

private fun classLabel(c: Int) = when (c) { 0x06 -> " (still image)"; 0x0E -> " (video)"; 0xFF -> " (vendor specific)"; else -> "" }
