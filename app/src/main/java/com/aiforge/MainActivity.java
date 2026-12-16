package com.aiforge

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val engine = Engine(applicationContext)
        setContent { Calm { Home(engine) } }
    }
}

@Composable
fun Calm(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) darkColorScheme(
        primary = Color(0xFFA9CDBB), onPrimary = Color(0xFF10261D), background = Color(0xFF15222A),
        surface = Color(0xFF1F313A), onBackground = Color(0xFFE5EFEC), onSurface = Color(0xFFE5EFEC))
    else lightColorScheme(
        primary = Color(0xFF4F7F78), onPrimary = Color.White, background = Color(0xFFEDF3F4),
        surface = Color(0xFFDCE9E3), onBackground = Color(0xFF243B45), onSurface = Color(0xFF243B45))
    MaterialTheme(colors) { Surface(Modifier.fillMaxSize(), color = colors.background, content = content) }
}

/** One sentence, three typefaces. */
@Composable
fun Sentence(a: String, b: String, c: String, size: Int) = Text(buildAnnotatedString {
    withStyle(SpanStyle(fontFamily = FontFamily.Serif)) { append(a) }
    withStyle(SpanStyle(fontFamily = FontFamily.Cursive, fontSize = (size * 1.35f).sp)) { append(b) }
    withStyle(SpanStyle(fontFamily = FontFamily.SansSerif)) { append(c) }
}, fontSize = size.sp, lineHeight = (size * 1.5f).sp)

@Composable
fun Home(engine: Engine) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("No root needed. Booting the result needs an unlocked bootloader.") }
    var apps by remember { mutableStateOf(listOf<String>()) }
    var target by remember { mutableStateOf("") }
    var names by remember { mutableStateOf(listOf<String>()) }
    var search by remember { mutableStateOf("") }
    var res by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    val plan = remember { mutableStateListOf<Change>() }

    fun <T> task(label: String, work: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true; note = label
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { work() } }
                .onSuccess { note = "Ready."; done(it) }
                .onFailure { note = it.message ?: "Something failed." }
            busy = false
        }
    }
    fun copy(uri: Uri, file: File) = file.also { f ->
        ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
    }

    @Composable
    fun picker(then: (Uri) -> Unit) =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(then) }
    fun temp() = File(ctx.filesDir, "pick_${System.nanoTime()}")

    val openImage = picker { uri ->
        task("Reading your image. This takes a while.", { copy(uri, engine.image); engine.inspect() }) {
            apps = it; plan.clear(); target = ""; names = emptyList()
        }
    }
    val openPicture = picker { u -> task("Loading picture.", { copy(u, temp()).path }) { value = it } }
    val addApp = picker { u -> task("Loading app.", { copy(u, temp()).path }) { plan.add(Change("add", "", value = it)) } }
    val boot = picker { u -> task("Loading animation.", { copy(u, temp()).path }) { plan.add(Change("boot", "", value = it)) } }

    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(), contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { Sentence("Make your system ", "feel like", " home.", 36) }
        item {
            Text(note)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        }
        item {
            Button({ openImage.launch("*/*") }, Modifier.fillMaxWidth().height(60.dp), enabled = !busy) {
                Text("Import system image")
            }
        }
        if (apps.isNotEmpty()) {
            item { Sentence("Choose what ", "you'd love", " to change.", 22) }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ addApp.launch("*/*") }) { Text("Add launcher or app") }
                    OutlinedButton({ boot.launch("application/zip") }) { Text("Boot animation") }
                }
            }
            item {
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(),
                    label = { Text(if (target.isEmpty()) "Find an app" else "Find text, color or drawable") })
            }
            if (target.isEmpty()) {
                items(apps.filter { it.contains(search, true) }.take(30)) { path ->
                    Text(path.substringAfterLast('/'), Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(18.dp))
                        .clickable(!busy) {
                            task("Looking inside.", { engine.resources(path) }) { target = path; names = it; search = "" }
                        }.padding(16.dp))
                }
            } else {
                item {
                    Row {
                        TextButton({ target = ""; res = ""; search = "" }) { Text("Back to apps") }
                        if (listOf("Settings.apk", "SystemUI.apk", "framework-res.apk").none { target.endsWith(it) })
                            TextButton({ plan.add(Change("remove", target)); target = "" }) { Text("Remove this app") }
                    }
                }
                if (res.isNotEmpty()) item {
                    Text(res)
                    OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), label = { Text("New text or #RRGGBB") })
                    Row {
                        if (res.startsWith("drawable/")) TextButton({ openPicture.launch("image/png") }) { Text("Pick PNG") }
                        Button({ plan.add(Change("overlay", target, res, value)); res = ""; value = "" },
                            enabled = value.isNotBlank() && !busy) { Text("Add change") }
                    }
                }
                items(names.filter { it.contains(search, true) }.take(40)) {
                    Text(it, Modifier.fillMaxWidth().clickable { res = it; value = "" }.padding(10.dp))
                }
            }
        }
        if (plan.isNotEmpty()) {
            item { Sentence("Your plan, ", "gently", " gathered.", 22) }
            items(plan.toList()) { c ->
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text(c.title, Modifier.weight(1f).padding(top = 12.dp))
                    TextButton({ plan.remove(c) }, enabled = !busy) { Text("Remove") }
                }
            }
            item {
                Button({ task("Building your image.", { engine.build(plan.toList()) }) { note = it; plan.clear(); apps = emptyList() } },
                    Modifier.fillMaxWidth().height(60.dp), enabled = !busy) { Text("Build patched image") }
            }
        }
    }
      }
          
