package com.mappingland.trimblepilot

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale
import kotlin.math.*

@SuppressLint("MissingPermission")
@Composable
fun TrimblePilotApp(engine: GnssEngine, btAdapter: BluetoothAdapter?) {
    val state by engine.state.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var selectedTab by remember { mutableIntStateOf(0) }
    val points = remember { mutableStateListOf<SurveyPoint>() }

    // Campos RTK / Estática
    var pointId by remember { mutableStateOf("P001") }
    var pointCode by remember { mutableStateOf("BMs") }
    var antennaInput by remember { mutableStateOf("2.000") }
    var staticRunning by remember { mutableStateOf(false) }
    var staticStartUtc by remember { mutableStateOf("") }
    var attachedStaticUri by remember { mutableStateOf<Uri?>(null) }

    // Campos NTRIP
    var ntripHost by remember { mutableStateOf("") }
    var ntripPort by remember { mutableStateOf("2101") }
    var ntripMount by remember { mutableStateOf("") }
    var ntripUser by remember { mutableStateOf("") }
    var ntripPass by remember { mutableStateOf("") }

    // Campos Replanteo
    var targetEast by remember { mutableStateOf("") }
    var targetNorth by remember { mutableStateOf("") }
    var targetElev by remember { mutableStateOf("") }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        attachedStaticUri = uri
    }

    Column(modifier = Modifier.fillMaxSize().background(Color(0xFF121417)).padding(12.dp)) {
        // Barra superior de estado GNSS en vivo
        val statusColor = when (state.fixCode) {
            4 -> Color(0xFF1B5E20)
            5 -> Color(0xFFE65100)
            else -> Color(0xFFB71C1C)
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = statusColor),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(10.dp)) {
                Text("${state.deviceName} | ${state.fixType} (${state.satellites} sats)", color = Color.White, fontWeight = FontWeight.Bold)
                Text(
                    String.format(Locale.US, "E: %.4f  N: %.4f  Z: %.4f", state.easting, state.northing, state.elevation),
                    color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold
                )
                Text(
                    String.format(Locale.US, "HRMS: %.3f m | VRMS: %.3f m | UTC: %s", state.hrms, state.vrms, state.utcTime),
                    color = Color.White, fontSize = 12.sp
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // Pestañas de los 4 módulos solicitados
        TabRow(selectedTabIndex = selectedTab) {
            listOf("1. Equipo", "2. RTK", "3. Replanteo", "4. Estática").forEachIndexed { idx, title ->
                Tab(selected = selectedTab == idx, onClick = { selectedTab = idx }, text = { Text(title, fontSize = 12.sp) })
            }
        }

        Spacer(Modifier.height(10.dp))

        when (selectedTab) {
            // MÓDULO 1: CONEXIÓN BLUETOOTH Y NTRIP
            0 -> {
                Text("Receptores Trimble emparejados (R8s / R12i):", color = Color.White, fontWeight = FontWeight.Bold)
                val paired = btAdapter?.bondedDevices?.toList() ?: emptyList()
                LazyColumn(Modifier.height(140.dp)) {
                    items(paired) { dev ->
                        Button(
                            onClick = { engine.connectBluetooth(dev, scope) },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        ) {
                            Text("Conectar: ${dev.name} (${dev.address})")
                        }
                    }
                }
                OutlinedTextField(
                    value = antennaInput,
                    onValueChange = {
                        antennaInput = it
                        engine.antennaHeight = it.toDoubleOrNull() ?: 0.0
                    },
                    label = { Text("Altura Bastón (m) [0.000 si R12i IMU activo]") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Text("Corrección NTRIP (opcional si no usas radio UHF):", color = Color.White, fontWeight = FontWeight.Bold)
                Row {
                    OutlinedTextField(ntripHost, { ntripHost = it }, label = { Text("IP/Host") }, modifier = Modifier.weight(2f))
                    Spacer(Modifier.width(4.dp))
                    OutlinedTextField(ntripPort, { ntripPort = it }, label = { Text("Puerto") }, modifier = Modifier.weight(1f))
                }
                Row {
                    OutlinedTextField(ntripMount, { ntripMount = it }, label = { Text("Mountpoint") }, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(4.dp))
                    OutlinedTextField(ntripUser, { ntripUser = it }, label = { Text("Usuario") }, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(4.dp))
                    OutlinedTextField(ntripPass, { ntripPass = it }, label = { Text("Clave") }, modifier = Modifier.weight(1f))
                }
                Button(
                    onClick = { engine.startNtrip(ntripHost, ntripPort.toIntOrNull() ?: 2101, ntripMount, ntripUser, ntripPass, scope) },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                ) { Text("Conectar NTRIP (${state.ntripStatus})") }
            }

            // MÓDULO 2: MEDICIÓN RTK Y EXPORTACIÓN
            1 -> {
                OutlinedTextField(pointId, { pointId = it }, label = { Text("ID Punto") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pointCode, { pointCode = it }, label = { Text("Código / Descripción") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        points.add(
                            SurveyPoint(
                                id = pointId, code = pointCode,
                                easting = state.easting, northing = state.northing, elevation = state.elevation,
                                hrms = state.hrms, vrms = state.vrms, fixType = state.fixType,
                                antennaHeight = engine.antennaHeight, mode = "RTK",
                                startUtc = state.utcTime, endUtc = state.utcTime
                            )
                        )
                        pointId = incrementId(pointId)
                    },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) { Text("GRABAR PUNTO RTK", fontSize = 16.sp, fontWeight = FontWeight.Bold) }

                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { exportAndShareCsv(context, points, null) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Enviar CSV de Puntos por Correo (${points.size})") }

                LazyColumn(Modifier.fillMaxSize().padding(top = 6.dp)) {
                    items(points.reversed()) { p ->
                        Text(
                            String.format(Locale.US, "%s (%s) | E:%.3f N:%.3f Z:%.3f [%s]", p.id, p.code, p.easting, p.northing, p.elevation, p.mode),
                            color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.padding(vertical = 3.dp)
                        )
                    }
                }
            }

            // MÓDULO 3: REPLANTEO
            2 -> {
                OutlinedTextField(targetEast, { targetEast = it }, label = { Text("Este Objetivo (m)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(targetNorth, { targetNorth = it }, label = { Text("Norte Objetivo (m)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(targetElev, { targetElev = it }, label = { Text("Cota Objetivo (m)") }, modifier = Modifier.fillMaxWidth())

                val tE = targetEast.toDoubleOrNull()
                val tN = targetNorth.toDoubleOrNull()
                val tZ = targetElev.toDoubleOrNull()

                if (tE != null && tN != null) {
                    val dE = tE - state.easting
                    val dN = tN - state.northing
                    val dist = hypot(dE, dN)
                    val az = (Math.toDegrees(atan2(dE, dN)) + 360.0) % 360.0
                    val dZ = if (tZ != null) tZ - state.elevation else 0.0

                    Card(Modifier.fillMaxWidth().padding(top = 12.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF1E242B))) {
                        Column(Modifier.padding(14.dp)) {
                            Text(String.format(Locale.US, "DISTANCIA: %.3f m  |  AZIMUT: %.1f°", dist, az), color = Color.Yellow, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Text(String.format(Locale.US, "Mover Norte/Sur: %+.3f m (%s)", dN, if (dN >= 0) "AL NORTE" else "AL SUR"), color = Color.White, fontSize = 15.sp)
                            Text(String.format(Locale.US, "Mover Este/Oeste: %+.3f m (%s)", dE, if (dE >= 0) "AL ESTE" else "AL OESTE"), color = Color.White, fontSize = 15.sp)
                            if (tZ != null) {
                                Text(String.format(Locale.US, "Corte / Relleno: %+.3f m (%s)", dZ, if (dZ >= 0) "SUBIR / RELLENO" else "BAJAR / CORTE"), color = Color.Cyan, fontSize = 15.sp)
                            }
                        }
                    }
                }
            }

            // MÓDULO 4: MEDICIÓN ESTÁTICA Y ENVÍO POR CORREO
            3 -> {
                Text("1. Enciende el registro interno (T02/T04/RINEX) en tu Trimble R8s o R12i.", color = Color.LightGray, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(pointId, { pointId = it }, label = { Text("Nombre Estación / Punto Estático") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(antennaInput, { antennaInput = it; engine.antennaHeight = it.toDoubleOrNull() ?: 0.0 }, label = { Text("Altura Antena Estática (m)") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))

                if (!staticRunning) {
                    Button(
                        onClick = { staticStartUtc = state.utcTime; staticRunning = true },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0))
                    ) { Text("INICIAR SESIÓN ESTÁTICA", fontWeight = FontWeight.Bold) }
                } else {
                    Button(
                        onClick = {
                            points.add(
                                SurveyPoint(
                                    id = pointId, code = "ESTATICA",
                                    easting = state.easting, northing = state.northing, elevation = state.elevation,
                                    hrms = state.hrms, vrms = state.vrms, fixType = state.fixType,
                                    antennaHeight = engine.antennaHeight, mode = "ESTATICA",
                                    startUtc = staticStartUtc, endUtc = state.utcTime
                                )
                            )
                            staticRunning = false
                            pointId = incrementId(pointId)
                        },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))
                    ) { Text("FINALIZAR ESTÁTICA (Inicio: $staticStartUtc)", fontWeight = FontWeight.Bold) }
                }

                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { filePicker.launch("*/*") },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (attachedStaticUri == null) "Adjuntar archivo T02/T04/RINEX del receptor" else "Archivo crudo adjunto OK") }

                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { exportAndShareCsv(context, points, attachedStaticUri) },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
                ) { Text("ENVIAR BITÁCORA + ARCHIVO POR CORREO", fontWeight = FontWeight.Bold) }
            }
        }
    }
}

private fun incrementId(id: String): String {
    val num = id.filter { it.isDigit() }
    val prefix = id.filter { !it.isDigit() }
    return if (num.isNotEmpty()) {
        val next = (num.toInt() + 1).toString().padStart(num.length, '0')
        "$prefix$next"
    } else "${id}_1"
}

private fun exportAndShareCsv(context: Context, points: List<SurveyPoint>, extraFileUri: Uri?) {
    val file = File(context.cacheDir, "levantamiento_trimble.csv")
    val sb = StringBuilder("ID,Codigo,Este,Norte,Cota,HRMS,VRMS,Solucion,AltAntena,Modo,InicioUTC,FinUTC\n")
    points.forEach {
        sb.append(String.format(Locale.US, "%s,%s,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%.3f,%s,%s,%s\n",
            it.id, it.code, it.easting, it.northing, it.elevation, it.hrms, it.vrms, it.fixType, it.antennaHeight, it.mode, it.startUtc, it.endUtc))
    }
    file.writeText(sb.toString())
    val csvUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    val uris = arrayListOf(csvUri)
    if (extraFileUri != null) uris.add(extraFileUri)

    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "*/*"
        putExtra(Intent.EXTRA_SUBJECT, "Datos GNSS Trimble - Levantamiento / Estática")
        putExtra(Intent.EXTRA_TEXT, "Adjunto bitácora CSV y archivo crudo de sesión.")
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Enviar por correo"))
}