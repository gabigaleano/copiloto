package com.copiloto.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.copiloto.app.nav.Navigator
import com.copiloto.app.places.Place
import com.copiloto.app.search.Photon
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import com.copiloto.app.places.Shortcuts
import com.copiloto.app.widget.NavListener
import com.copiloto.app.widget.Weather
import com.copiloto.app.widget.WidgetService
import java.util.UUID

private val Gold = Color(0xFFD4AF37)
private val Surface = Color(0xFF1C1C1E)
private val Surface2 = Color(0xFF2C2C2E)
private val Dim = Color.White.copy(alpha = 0.55f)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Gold, surface = Surface, background = Color.Black)) {
                Home()
            }
        }
    }
}

@Composable
private fun Home() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var places by remember { mutableStateOf(prefs.places) }
    var navigator by remember { mutableStateOf(prefs.navigator) }
    var autoWidget by remember { mutableStateOf(prefs.autoWidget) }
    var editing by remember { mutableStateOf<Place?>(null) }
    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<Photon.Suggestion>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchTop by remember { mutableIntStateOf(0) }
    var searchFailed by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        val text = query.trim()
        if (text.length < 3) { suggestions = emptyList(); searching = false; return@LaunchedEffect }
        delay(300)   // wait for a pause in typing
        searching = true
        val r = withContext(Dispatchers.IO) { runCatching { Photon.search(text, prefs.lastLocation) } }
        suggestions = r.getOrDefault(emptyList())
        searchFailed = r.isFailure
        searching = false
    }

    // Permission state, re-read whenever we come back from a settings screen.
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumeTick++
        Weather.rememberLocation(context)   // cache for the widget's weather (see Weather)
    }
    val notifAccess = remember(resumeTick) {
        Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")?.contains(context.packageName) == true
    }
    val overlay = remember(resumeTick) { Settings.canDrawOverlays(context) }
    val location = remember(resumeTick) {
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
    val askPerms = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { resumeTick++; Weather.rememberLocation(context) }

    fun save(list: List<Place>) { places = list; prefs.places = list; Shortcuts.sync(context, list) }

    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(scroll).padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        // The widget runs in its own service (it can also start/stop on its own with navigation): poll its flag.
        var widgetOn by remember { mutableStateOf(WidgetService.running) }
        LaunchedEffect(Unit) { while (true) { widgetOn = WidgetService.running; delay(700) } }
        BrandHeader(widgetOn = widgetOn, canShow = overlay) {
            if (widgetOn) context.startService(Intent(context, WidgetService::class.java).setAction(WidgetService.ACTION_STOP))
            else context.startForegroundService(Intent(context, WidgetService::class.java))
            widgetOn = !widgetOn
        }

        Box(Modifier.onGloballyPositioned { searchTop = it.positionInParent().y.toInt() }) { Section("¿A dónde vamos?") }
        val focus = LocalFocusManager.current
        fun pick(sg: Photon.Suggestion) { focus.clearFocus(); Navigator.goTo(context, sg.lat, sg.lng) }
        fun goTyped() {
            val text = query.trim()
            if (text.isBlank()) return
            suggestions.firstOrNull()?.let { pick(it) } ?: run { focus.clearFocus(); Navigator.searchIn(context, text) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("Dirección o lugar") },
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Dim) },
                trailingIcon = {
                    when {
                        searching -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Gold)
                        query.isNotEmpty() -> IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Borrar", tint = Dim) }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { goTyped() }),
                modifier = Modifier.weight(1f).onFocusChanged { f ->
                    if (f.isFocused) scope.launch { delay(250); scroll.animateScrollTo(searchTop) }
                },
            )
            Spacer(Modifier.width(10.dp))
            GoButton(enabled = query.isNotBlank()) { goTyped() }
        }
        if (query.trim().length >= 3 && (suggestions.isNotEmpty() || !searching)) {
            Spacer(Modifier.height(8.dp))
            Card {
                suggestions.forEachIndexed { i, sg ->
                    if (i > 0) HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                    Row(
                        Modifier.fillMaxWidth().clickable { pick(sg) }.padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Place, null, tint = Gold, modifier = Modifier.size(20.dp))
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(sg.title, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (sg.subtitle.isNotBlank())
                                Text(sg.subtitle, color = Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (suggestions.isEmpty()) {
                    Text(if (searchFailed) "Sin conexión para sugerir direcciones" else "Sin sugerencias",
                        color = Dim, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                }
                HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
                Row(
                    Modifier.fillMaxWidth().clickable { focus.clearFocus(); Navigator.searchIn(context, query.trim()) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = Dim, modifier = Modifier.size(20.dp))
                    Text(
                        "Buscar «${query.trim()}» en ${if (navigator == Prefs.Navigator.WAZE) "Waze" else "Maps"}",
                        color = Dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }
        }

        if (!notifAccess || !overlay || !location) {
            Section("Para empezar")
            Card {
                SetupRow(Icons.Rounded.Notifications, "Acceso a notificaciones", "Detecta cuándo navegás y qué canción suena", notifAccess) {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
                SetupRow(Icons.Rounded.PictureInPicture, "Mostrar sobre otras apps", "Para dibujar el widget sobre el mapa", overlay) {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                }
                SetupRow(Icons.Rounded.WbSunny, "Ubicación aproximada", "Solo para el clima de tu zona", location) {
                    val p = mutableListOf(Manifest.permission.ACCESS_COARSE_LOCATION)
                    if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
                    askPerms.launch(p.toTypedArray())
                }
            }
        }

        Section("Navegar con")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (n in Prefs.Navigator.entries) {
                val ok = remember(n) { Navigator.installed(context, n) }
                val on = n == navigator
                Box(
                    Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(14.dp))
                        .background(if (on) Gold.copy(alpha = 0.16f) else Surface)
                        .then(if (on) Modifier.border(1.5.dp, Gold, RoundedCornerShape(14.dp)) else Modifier)
                        .clickable(enabled = ok) { navigator = n; prefs.navigator = n },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (n == Prefs.Navigator.MAPS) "Google Maps" else "Waze",
                        color = when { on -> Gold; ok -> Color.White; else -> Color.White.copy(alpha = 0.25f) },
                        fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    )
                }
            }
        }

        Section("Lugares")
        if (places.isEmpty()) {
            Text("Guardá Casa, Trabajo o los que uses seguido: un toque y arranca la navegación.", color = Dim, fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 10.dp))
        }
        places.forEach { p ->
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(RoundedCornerShape(16.dp)).background(Surface)
                    .clickable { Navigator.go(context, p.address) }.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(Surface2), contentAlignment = Alignment.Center) {
                    Icon(placeIcon(p.icon), null, tint = Gold, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(p.name, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(p.address, color = Dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { editing = p }) { Icon(Icons.Rounded.Edit, "Editar", tint = Dim) }
            }
        }
        OutlinedButton(
            onClick = { editing = Place(UUID.randomUUID().toString(), "", "", if (places.none { it.icon == "home" }) "home" else "star") },
            shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(50.dp),
        ) { Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(6.dp)); Text("Agregar lugar") }

        Section("Widget")
        Card {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Abrir solo al navegar", color = Color.White, fontSize = 15.sp)
                    Text(
                        if (navigator == Prefs.Navigator.WAZE) "Con Waze aparece al abrir Waze y se va al cerrarlo"
                        else "Aparece al empezar una ruta en Maps y se va al terminar",
                        color = Dim, fontSize = 12.sp,
                    )
                }
                Switch(checked = autoWidget, onCheckedChange = { autoWidget = it; prefs.autoWidget = it },
                    colors = SwitchDefaults.colors(checkedTrackColor = Gold, checkedThumbColor = Color.Black))
            }
            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
            Row(
                Modifier.fillMaxWidth().clickable(enabled = overlay) {
                    context.startForegroundService(Intent(context, WidgetService::class.java))
                }.padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                Text("Mostrar el widget ahora", color = if (overlay) Gold else Dim, fontSize = 15.sp)
            }
        }
        Spacer(Modifier.height(32.dp))
    }

    editing?.let { p ->
        EditPlaceDialog(
            place = p,
            isNew = places.none { it.id == p.id },
            onDismiss = { editing = null },
            onSave = { updated ->
                save(if (places.any { it.id == updated.id }) places.map { if (it.id == updated.id) updated else it } else places + updated)
                editing = null
            },
            onDelete = { save(places.filter { it.id != p.id }); editing = null },
            onPin = { updated -> Shortcuts.pin(context, updated) },
        )
    }
}

private fun placeIcon(key: String): ImageVector = when (key) {
    "home" -> Icons.Rounded.Home
    "work" -> Icons.Rounded.Work
    else -> Icons.Rounded.Star
}

@Composable
private fun Section(text: String) {
    Text(text.uppercase(), color = Color.White.copy(alpha = 0.45f), fontSize = 12.sp, fontWeight = FontWeight.Medium,
        letterSpacing = 1.sp, modifier = Modifier.padding(start = 4.dp, top = 28.dp, bottom = 10.dp))
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface), content = content)
}

@Composable
private fun SetupRow(icon: ImageVector, title: String, subtitle: String, done: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !done, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (done) Dim else Gold, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, color = Color.White, fontSize = 15.sp)
            Text(subtitle, color = Dim, fontSize = 12.sp)
        }
        if (done) Icon(Icons.Rounded.CheckCircle, "Listo", tint = Color(0xFF30D158))
        else Text("Activar", color = Gold, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun GoButton(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(if (enabled) Gold else Surface2)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.Navigation, "Ir", tint = if (enabled) Color.Black else Dim) }
}

@Composable
private fun EditPlaceDialog(
    place: Place, isNew: Boolean,
    onDismiss: () -> Unit, onSave: (Place) -> Unit, onDelete: () -> Unit, onPin: (Place) -> Boolean,
) {
    var name by remember { mutableStateOf(place.name) }
    var address by remember { mutableStateOf(place.address) }
    var icon by remember { mutableStateOf(place.icon) }
    val valid = name.isNotBlank() && address.isNotBlank()
    val current = place.copy(name = name.trim(), address = address.trim(), icon = icon)
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface,
        title = { Text(if (isNew) "Nuevo lugar" else "Editar lugar") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((key, label) in listOf("home" to "Casa", "work" to "Trabajo", "star" to "Otro")) {
                        FilterChip(
                            selected = icon == key,
                            onClick = {
                                if (name.isBlank() || name == "Casa" || name == "Trabajo") name = if (key == "star") "" else label
                                icon = key
                            },
                            label = { Text(label) },
                            leadingIcon = { Icon(placeIcon(key), null, modifier = Modifier.size(18.dp)) },
                        )
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(address, { address = it }, label = { Text("Dirección") }, singleLine = true,
                    placeholder = { Text("Av. Corrientes 1234, CABA") }, modifier = Modifier.fillMaxWidth())
                if (!isNew) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { if (valid && !onPin(current))
                            android.widget.Toast.makeText(context, "Tu inicio no permite accesos directos", android.widget.Toast.LENGTH_SHORT).show()
                        }) { Text("Agregar al inicio") }
                        TextButton(onClick = onDelete) { Text("Borrar", color = Color(0xFFFF6961)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onSave(current) }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar", color = Dim) } },
    )
}

/** Logo tile + name + one-line promise; the chip on the right shows (and toggles) the widget. */
@Composable
private fun BrandHeader(widgetOn: Boolean, canShow: Boolean, onToggle: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF141416)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                androidx.compose.ui.res.painterResource(R.drawable.ic_launcher_fg), null,
                tint = Color.Unspecified, modifier = Modifier.size(64.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Copiloto", color = Color.White, fontSize = 24.sp, lineHeight = 26.sp,
                    fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp, modifier = Modifier.weight(1f),
                )
                WidgetChip(widgetOn, enabled = widgetOn || canShow, onToggle)
            }
            Text(
                "Maps o Waze, con tu música y el clima", color = Dim, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Pill showing whether the floating widget is on; tap to turn it on or off. */
@Composable
private fun WidgetChip(on: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.clip(CircleShape).background(Surface2.copy(alpha = 0.3f))
            .border(1.dp, Surface2, CircleShape).clickable(enabled = enabled, onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (on) Gold else Color.White.copy(alpha = 0.25f)))
        Spacer(Modifier.width(6.dp))
        Text(
            if (on) "Widget activo" else "Widget apagado",
            color = if (on) Color.White.copy(alpha = 0.85f) else Dim, fontSize = 13.sp, fontWeight = FontWeight.Medium,
        )
    }
}
