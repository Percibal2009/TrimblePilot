package com.mappingland.trimblepilot

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Socket
import java.util.Base64
import java.util.UUID
import kotlin.math.*

data class GnssState(
    val connected: Boolean = false,
    val deviceName: String = "Sin conectar",
    val fixType: String = "SIN SEÑAL",
    val fixCode: Int = 0,
    val easting: Double = 0.0,
    val northing: Double = 0.0,
    val elevation: Double = 0.0,
    val utmZone: String = "18S",
    val hrms: Double = 99.9,
    val vrms: Double = 99.9,
    val satellites: Int = 0,
    val utcTime: String = "--:--:--",
    val utcDate: String = "--/--/----",
    val ntripStatus: String = "NTRIP Apagado"
)

data class SurveyPoint(
    val id: String,
    val code: String,
    val easting: Double,
    val northing: Double,
    val elevation: Double,
    val hrms: Double,
    val vrms: Double,
    val fixType: String,
    val antennaHeight: Double,
    val mode: String, // "RTK" o "ESTATICA"
    val startUtc: String,
    val endUtc: String
)

class GnssEngine {
    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val _state = MutableStateFlow(GnssState())
    val state: StateFlow<GnssState> = _state

    private var btSocket: BluetoothSocket? = null
    private var btOut: OutputStream? = null
    private var btJob: Job? = null
    private var ntripJob: Job? = null

    private var lastLat = 0.0
    private var lastLon = 0.0
    private var lastRawZ = 0.0
    private var lastSigmaLat = 99.9
    private var lastSigmaLon = 99.9
    private var lastSigmaAlt = 99.9
    private var lastGgaSentence = ""

    var antennaHeight: Double = 2.000
    var forcedUtmZone: Int = 18

    @SuppressLint("MissingPermission")
fun connectBluetooth(device: BluetoothDevice, scope: CoroutineScope) {
    disconnect()
    btJob = scope.launch(Dispatchers.IO) {
        try {
            val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            btSocket = socket
            socket.connect()
            btOut = socket.outputStream
            _state.value = _state.value.copy(
                connected = true,
                deviceName = device.name ?: "Trimble",
                fixType = "CONECTADO (ESPERANDO NMEA)"
            )

            val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.US_ASCII))
            while (isActive && socket.isConnected) {
                val rawLine = reader.readLine() ?: break
                val dollarIdx = rawLine.indexOf('$')
                if (dollarIdx >= 0) {
                    parseNmea(rawLine.substring(dollarIdx).trim())
                }
            }
        } catch (e: Exception) {
            if (isActive) {
                _state.value = _state.value.copy(
                    connected = false,
                    deviceName = "Error BT: ${e.message ?: "socket cerrado"}"
                )
            }
        }
    }
}

    fun startNtrip(host: String, port: Int, mount: String, user: String, pass: String, scope: CoroutineScope) {
        ntripJob?.cancel()
        ntripJob = scope.launch(Dispatchers.IO) {
            try {
                _state.value = _state.value.copy(ntripStatus = "Conectando NTRIP...")
                val socket = Socket(host, port)
                val out = socket.getOutputStream()
                val auth = Base64.getEncoder().encodeToString("$user:$pass".toByteArray())
                val req = "GET /$mount HTTP/1.0\r\nUser-Agent: NTRIP TrimblePilot/0.1\r\nAuthorization: Basic $auth\r\n\r\n"
                out.write(req.toByteArray())
                out.flush()

                val input = socket.getInputStream()
                val buffer = ByteArray(2048)
                var lastGgaSent = 0L
                _state.value = _state.value.copy(ntripStatus = "NTRIP Activo ($mount)")

                while (isActive && socket.isConnected) {
                    val now = System.currentTimeMillis()
                    if (now - lastGgaSent > 5000 && lastGgaSentence.isNotBlank()) {
                        out.write((lastGgaSentence + "\r\n").toByteArray())
                        out.flush()
                        lastGgaSent = now
                    }
                    if (input.available() > 0) {
                        val read = input.read(buffer)
                        if (read > 0) {
                            btOut?.write(buffer, 0, read)
                            btOut?.flush()
                        }
                    } else {
                        delay(50)
                    }
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(ntripStatus = "Error NTRIP: ${e.message}")
            }
        }
    }

    fun disconnect() {
    ntripJob?.cancel()
    try {
        btOut?.close()
    } catch (_: Exception) {}
    btOut = null
    try {
        btSocket?.close()
    } catch (_: Exception) {}
    btSocket = null
    btJob?.cancel()
    btJob = null
    _state.value = GnssState()
}

private fun parseNmea(line: String) {
    val clean = if (line.startsWith("$")) line.substring(1) else line
    val star = clean.indexOf('*')
    val body = if (star >= 0) clean.substring(0, star) else clean
    val parts = body.split(",")
    val type = parts.firstOrNull()?.trim().orEmpty()

    when {
        type.endsWith("GGA") && parts.size >= 8 -> {
            lastGgaSentence = "$$body"
            val utc = formatUtc(parts.getOrNull(1).orEmpty().trim())
            val lat = nmeaToDeg(
                parts.getOrNull(2).orEmpty().trim(),
                parts.getOrNull(3).orEmpty().trim()
            )
            val lon = nmeaToDeg(
                parts.getOrNull(4).orEmpty().trim(),
                parts.getOrNull(5).orEmpty().trim()
            )
            val fix = parts.getOrNull(6)?.trim()?.toIntOrNull() ?: 0
            val sats = parts.getOrNull(7)?.trim()?.toIntOrNull() ?: 0
            val ortho = parts.getOrNull(9)?.trim()?.toDoubleOrNull() ?: 0.0

            val label = when (fix) {
                4 -> "RTK FIXED"
                5 -> "RTK FLOAT"
                2 -> "DGPS"
                1 -> "AUTÓNOMO"
                else -> "SIN SOLUCIÓN"
            }

            if (lat != null && lon != null) {
                lastLat = lat
                lastLon = lon
                lastRawZ = ortho
                val utm = toUtm(lat, lon, ortho - antennaHeight, forcedUtmZone)
                _state.value = _state.value.copy(
                    utcTime = utc,
                    fixCode = fix,
                    fixType = label,
                    satellites = sats,
                    easting = utm.first,
                    northing = utm.second,
                    elevation = utm.third,
                    utmZone = "${forcedUtmZone}S"
                )
            } else {
                _state.value = _state.value.copy(
                    utcTime = utc,
                    fixCode = fix,
                    fixType = label,
                    satellites = sats
                )
            }
        }
        type.endsWith("GST") && parts.size >= 9 -> {
            lastSigmaLat = parts.getOrNull(6)?.trim()?.toDoubleOrNull() ?: 99.9
            lastSigmaLon = parts.getOrNull(7)?.trim()?.toDoubleOrNull() ?: 99.9
            lastSigmaAlt = parts.getOrNull(8)?.trim()?.toDoubleOrNull() ?: 99.9
            val hrms = sqrt(lastSigmaLat * lastSigmaLat + lastSigmaLon * lastSigmaLon)
            _state.value = _state.value.copy(hrms = hrms, vrms = lastSigmaAlt)
        }
        type.endsWith("ZDA") && parts.size >= 5 -> {
            val utc = formatUtc(parts.getOrNull(1).orEmpty().trim())
            val day = parts.getOrNull(2).orEmpty().trim()
            val month = parts.getOrNull(3).orEmpty().trim()
            val year = parts.getOrNull(4).orEmpty().trim()
            _state.value = _state.value.copy(
                utcTime = utc,
                utcDate = "$day/$month/$year"
            )
        }
    }
}

    private fun nmeaToDeg(v: String, h: String): Double? {
        val raw = v.toDoubleOrNull() ?: return null
        val deg = (raw / 100.0).toInt()
        val min = raw - deg * 100.0
        var dec = deg + min / 60.0
        if (h == "S" || h == "W") dec = -dec
        return dec
    }

    private fun formatUtc(raw: String): String {
        if (raw.length < 6) return raw
        return "${raw.substring(0, 2)}:${raw.substring(2, 4)}:${raw.substring(4, 6)}"
    }

    private fun toUtm(latDeg: Double, lonDeg: Double, z: Double, zone: Int): Triple<Double, Double, Double> {
        val a = 6378137.0
        val f = 1.0 / 298.257223563
        val e2 = 2 * f - f * f
        val ep2 = e2 / (1.0 - e2)
        val k0 = 0.9996
        val lon0 = Math.toRadians((zone - 1) * 6.0 - 180.0 + 3.0)
        val lat = Math.toRadians(latDeg)
        val lon = Math.toRadians(lonDeg)

        val sinL = sin(lat)
        val cosL = cos(lat)
        val tanL = tan(lat)
        val n = a / sqrt(1.0 - e2 * sinL * sinL)
        val t = tanL * tanL
        val c = ep2 * cosL * cosL
        val ac = cosL * (lon - lon0)

        val m = a * (
            (1.0 - e2 / 4.0 - 3.0 * e2 * e2 / 64.0 - 5.0 * e2.pow(3) / 256.0) * lat -
            (3.0 * e2 / 8.0 + 3.0 * e2 * e2 / 32.0 + 45.0 * e2.pow(3) / 1024.0) * sin(2.0 * lat) +
            (15.0 * e2 * e2 / 256.0 + 45.0 * e2.pow(3) / 1024.0) * sin(4.0 * lat) -
            (35.0 * e2.pow(3) / 3072.0) * sin(6.0 * lat)
        )

        val east = 500000.0 + k0 * n * (
            ac + (1.0 - t + c) * ac.pow(3) / 6.0 +
            (5.0 - 18.0 * t + t * t + 72.0 * c - 58.0 * ep2) * ac.pow(5) / 120.0
        )
        var north = k0 * (
            m + n * tanL * (
                ac * ac / 2.0 + (5.0 - t + 9.0 * c + 4.0 * c * c) * ac.pow(4) / 24.0 +
                (61.0 - 58.0 * t + t * t + 600.0 * c - 330.0 * ep2) * ac.pow(6) / 720.0
            )
        )
        if (latDeg < 0.0) north += 10000000.0
        return Triple(east, north, z)
    }
}
