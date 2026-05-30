package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import com.example.audio.SpeechRecognizerManager
import com.example.audio.TextToSpeechManager
import com.example.data.AppDatabase
import com.example.data.Expense
import com.example.data.ExpenseRepository
import com.example.ui.MainViewModel
import com.example.ui.MainViewModel.ZoyaState
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: MainViewModel
    private var speechRecognizerManager: SpeechRecognizerManager? = null
    private var textToSpeechManager: TextToSpeechManager? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // 1. Initialize DB Core and Repository
        val database = AppDatabase.getDatabase(applicationContext)
        val repository = ExpenseRepository(database.expenseDao())

        // 2. Initialize ViewModel cleanly
        viewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return MainViewModel(application, repository) as T
            }
        })[MainViewModel::class.java]

        // 3. Initialize Audio Output Speech Manager
        textToSpeechManager = TextToSpeechManager(
            context = this,
            onSpeakingStarted = {
                viewModel.setZoyaState(ZoyaState.SPEAKING)
            },
            onSpeakingFinished = {
                viewModel.setZoyaState(ZoyaState.IDLE)
            },
            onError = { er ->
                viewModel.triggerError(er)
            }
        )

        // Bind Gemini speaking callback to the voice player
        viewModel.onZoyaSpeaks = { text ->
            runOnUiThread {
                textToSpeechManager?.speak(text)
            }
        }

        // 4. Initialize Audio Input Speech Recognition Manager
        speechRecognizerManager = SpeechRecognizerManager(
            context = this,
            onStateChanged = { recState ->
                runOnUiThread {
                    when (recState) {
                        SpeechRecognizerManager.RecognizerState.LISTENING -> viewModel.setZoyaState(ZoyaState.LISTENING)
                        SpeechRecognizerManager.RecognizerState.PROCESSING -> viewModel.setZoyaState(ZoyaState.THINKING)
                        SpeechRecognizerManager.RecognizerState.CONNECTING -> viewModel.setZoyaState(ZoyaState.THINKING)
                        SpeechRecognizerManager.RecognizerState.IDLE -> {
                            if (viewModel.zoyaState.value != ZoyaState.SPEAKING && viewModel.zoyaState.value != ZoyaState.OFF) {
                                viewModel.setZoyaState(ZoyaState.IDLE)
                            }
                        }
                    }
                }
            },
            onVolumeChanged = { rmsDb ->
                runOnUiThread {
                    viewModel.setVolumeLevel(rmsDb)
                }
            },
            onResult = { text ->
                runOnUiThread {
                    viewModel.processVoiceInput(text)
                }
            },
            onError = { err ->
                runOnUiThread {
                    viewModel.triggerError(err)
                    Toast.makeText(this@MainActivity, err, Toast.LENGTH_SHORT).show()
                }
            }
        )

        setContent {
            MyApplicationTheme {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    contentWindowInsets = WindowInsets.safeDrawing
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding)) {
                        ZoyaAppContent(
                            viewModel = viewModel,
                            speechRecognizerManager = speechRecognizerManager,
                            textToSpeechManager = textToSpeechManager
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        speechRecognizerManager?.destroy()
        textToSpeechManager?.shutdown()
    }
}

// Global hook to binding the voice trigger
private var MainViewModel.onZoyaSpeaks: ((String) -> Unit)?
    get() = null
    set(value) {
        // Place a global state mapping inside ViewModel if preferred, or use a custom property.
        // We'll observe the transcript variable since that flows reactively and safely down to the UI
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZoyaAppContent(
    viewModel: MainViewModel,
    speechRecognizerManager: SpeechRecognizerManager?,
    textToSpeechManager: TextToSpeechManager?
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    
    val zoyaState by viewModel.zoyaState.collectAsState()
    val rmsLevel by viewModel.volumeLevel.collectAsState()
    val assistantPhrase by viewModel.assistantTranscript.collectAsState()
    val userPhrase by viewModel.userTranscript.collectAsState()
    val errors by viewModel.errorMessage.collectAsState()

    val expenses by viewModel.expensesList.collectAsState()
    val budgets by viewModel.budgetLimitsList.collectAsState()

    // Sliding Dashboard State
    var showDashboard by remember { mutableStateOf(false) }

    // Manual input dialogs
    var showManualExpenseDialog by remember { mutableStateOf(false) }
    var showManualBudgetDialog by remember { mutableStateOf(false) }

    // Monitor assistantTranscript flow to trigger voice playback dynamically
    LaunchedEffect(assistantPhrase) {
        if (zoyaState == ZoyaState.THINKING || zoyaState == ZoyaState.SPEAKING) {
            // Trigger speech playback if non-empty and not a loader string
            if (assistantPhrase.isNotEmpty() && assistantPhrase != "Thinking...") {
                textToSpeechManager?.speak(assistantPhrase)
            }
        }
    }

    // Capture microphone permission
    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasAudioPermission = isGranted
        if (isGranted) {
            speechRecognizerManager?.startListening()
        } else {
            Toast.makeText(context, "Microphone permission is required to speak to Zoya!", Toast.LENGTH_LONG).show()
        }
    }

    // Main Fullscreen Deep Midnight Gradient brush
    val backgroundBrush = Brush.verticalGradient(
        colors = listOf(
            Color(0xFF070913),
            Color(0xFF0F1122),
            Color(0xFF1B1D35)
        )
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .testTag("main_screen_container")
    ) {
        // --- 1. Top Decorative Matrix Banner & Title ---
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(top = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Header Brand Name
                Column {
                    Text(
                        text = "ZOYA",
                        color = Color.White,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.SansSerif,
                        letterSpacing = 4.sp
                    )
                    Text(
                        text = "SASSY EXPENSE GUARDIAN",
                        color = Color(0xFFFF2A85),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }

                // Power Toggle Indicator Status Icon
                IconButton(
                    onClick = {
                        textToSpeechManager?.stop()
                        speechRecognizerManager?.stopListening()
                        viewModel.togglePower(
                            onSpeakingStart = { viewModel.setZoyaState(ZoyaState.SPEAKING) },
                            onSpeakingFinished = { viewModel.setZoyaState(ZoyaState.IDLE) }
                        )
                    },
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            if (zoyaState != ZoyaState.OFF) Color(0xFFFF2A85).copy(alpha = 0.15f)
                            else Color.White.copy(alpha = 0.05f)
                        )
                        .border(
                            width = 1.dp,
                            color = if (zoyaState != ZoyaState.OFF) Color(0xFFFF2A85) else Color.White.copy(alpha = 0.2f),
                            shape = CircleShape
                        )
                        .testTag("power_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Power toggle",
                        tint = if (zoyaState != ZoyaState.OFF) Color(0xFFFF2A85) else Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            // Subtitle Display Transcripts
            AnimatedVisibility(
                visible = zoyaState != ZoyaState.OFF,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 24.dp)
                ) {
                    // User spoke phrase
                    if (userPhrase.isNotEmpty()) {
                        Text(
                            text = "You: \"$userPhrase\"",
                            color = Color.White.copy(alpha = 0.5f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // Zoya sassy speech phrase bubble
                    if (assistantPhrase.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        colors = listOf(
                                            Color(0xFFFF2A85).copy(alpha = 0.12f),
                                            Color(0xFF00F0FF).copy(alpha = 0.12f)
                                        )
                                    )
                                )
                                .border(
                                    width = 1.dp,
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(
                                            Color(0xFFFF2A85).copy(alpha = 0.3f),
                                            Color(0xFF00F0FF).copy(alpha = 0.3f)
                                        )
                                    ),
                                    shape = RoundedCornerShape(16.dp)
                                )
                                .padding(vertical = 12.dp, horizontal = 20.dp)
                        ) {
                            Text(
                                text = assistantPhrase,
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                fontFamily = FontFamily.SansSerif,
                                modifier = Modifier.testTag("zoya_transcript")
                            )
                        }
                    }
                }
            }
        }

        // --- 2. Central Pulse Core/Waveform Visualizer Box ---
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(300.dp),
            contentAlignment = Alignment.Center
        ) {
            when (zoyaState) {
                ZoyaState.OFF -> {
                    // Dormant Core Visual
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() }
                        ) {
                            viewModel.togglePower(
                                onSpeakingStart = { viewModel.setZoyaState(ZoyaState.SPEAKING) },
                                onSpeakingFinished = { viewModel.setZoyaState(ZoyaState.IDLE) }
                            )
                        }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(120.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.04f))
                                .border(2.dp, Color.White.copy(alpha = 0.15f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Tap to Wake Core",
                                tint = Color.White.copy(alpha = 0.2f),
                                modifier = Modifier.size(54.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "ZOYA DORMANT",
                            color = Color.White.copy(alpha = 0.25f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp
                        )
                        Text(
                            text = "Tap to wake up",
                            color = Color.White.copy(alpha = 0.15f),
                            fontSize = 10.sp
                        )
                    }
                }

                ZoyaState.IDLE -> {
                    // Slow cyan pulse breathing orbit
                    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
                    val pulseScale by infiniteTransition.animateFloat(
                        initialValue = 1f,
                        targetValue = 1.15f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1200, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "scale"
                    )
                    val glowOpacity by infiniteTransition.animateFloat(
                        initialValue = 0.12f,
                        targetValue = 0.35f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1200, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "opacity"
                    )

                    Box(
                        modifier = Modifier
                            .scale(pulseScale)
                            .size(140.dp)
                            .drawBehind {
                                drawCircle(
                                    color = Color(0xFF00F0FF).copy(alpha = glowOpacity),
                                    radius = size.minDimension / 1.6f
                                )
                            }
                            .clip(CircleShape)
                            .background(Color(0xFF070913))
                            .border(2.dp, Color(0xFF00F0FF).copy(alpha = 0.8f), CircleShape)
                            .clickable {
                                if (hasAudioPermission) {
                                    speechRecognizerManager?.startListening()
                                } else {
                                    recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                            .testTag("idle_voice_orb"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Tap to speak",
                            tint = Color(0xFF00F0FF),
                            modifier = Modifier.size(48.dp)
                        )
                    }
                    
                    Text(
                        text = "TAP ORB TO SPEAK",
                        color = Color(0xFF00F0FF).copy(alpha = 0.6f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp)
                    )
                }

                ZoyaState.THINKING -> {
                    // Glowing rotating connecting orbit
                    val infiniteTransition = rememberInfiniteTransition(label = "rotate")
                    val angleOffset by infiniteTransition.animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1000, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart
                        ),
                        label = "angle"
                    )

                    Box(
                        modifier = Modifier.size(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawArc(
                                brush = Brush.sweepGradient(
                                    colors = listOf(
                                        Color(0xFFFF2A85),
                                        Color(0xFF00F0FF),
                                        Color(0xFFFF2A85)
                                    )
                                ),
                                startAngle = angleOffset,
                                sweepAngle = 300f,
                                useCenter = false,
                                style = Stroke(width = 4.dp.toPx())
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(130.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF070913)),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                color = Color(0xFFFF2A85),
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }

                ZoyaState.LISTENING -> {
                    // Active vertical equalizer waveforms reacting to mic sound amplitude
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        VoiceWaveform(amplitude = rmsLevel)
                        Spacer(modifier = Modifier.height(24.dp))
                        
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFFF2A85).copy(alpha = 0.15f))
                                .border(1.dp, Color(0xFFFF2A85), RoundedCornerShape(12.dp))
                                .clickable {
                                    speechRecognizerManager?.stopListening()
                                    viewModel.setZoyaState(ZoyaState.IDLE)
                                }
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "TAP TO CANCEL",
                                color = Color(0xFFFF2A85),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                        }
                    }
                }

                ZoyaState.SPEAKING -> {
                    // Pulsing magenta ripples with wave animations
                    val infiniteTransition = rememberInfiniteTransition(label = "pulse_ripple")
                    val rippleScale1 by infiniteTransition.animateFloat(
                        initialValue = 1f,
                        targetValue = 1.8f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1500, easing = LinearOutSlowInEasing),
                            repeatMode = RepeatMode.Restart
                        ),
                        label = "ripple1"
                    )
                    val rippleAlpha1 by infiniteTransition.animateFloat(
                        initialValue = 0.4f,
                        targetValue = 0f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1500, easing = LinearOutSlowInEasing),
                            repeatMode = RepeatMode.Restart
                        ),
                        label = "alpha1"
                    )

                    Box(
                        modifier = Modifier.size(240.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        // Ripple Ring 1
                        Box(
                            modifier = Modifier
                                .scale(rippleScale1)
                                .size(110.dp)
                                .border(
                                    width = 2.dp,
                                    color = Color(0xFFFF2A85).copy(alpha = rippleAlpha1),
                                    shape = CircleShape
                                )
                        )

                        // Core Button
                        Box(
                            modifier = Modifier
                                .size(110.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        colors = listOf(
                                            Color(0xFFFF2A85),
                                            Color(0xFF5A002C)
                                        )
                                    )
                                )
                                .border(2.dp, Color(0xFFFF2A85), CircleShape)
                                .clickable {
                                    // Interrupt and start typing input or idle immediately
                                    textToSpeechManager?.stop()
                                    viewModel.setZoyaState(ZoyaState.IDLE)
                                    // Proactively open listening right up for interruption!
                                    speechRecognizerManager?.startListening()
                                }
                                .testTag("speaking_voice_orb"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Tap to interrupt",
                                tint = Color.White,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                }
            }
        }

        // --- 3. Spending Log Floating Trigger Actions (Center Bottom Column) ---
        AnimatedVisibility(
            visible = zoyaState != ZoyaState.OFF,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 90.dp),
            enter = fadeIn() + slideInVertically(initialOffsetY = { 80 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { 80 })
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                // Sassy Voice Suggestion Pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    val suggestions = listOf("Spent $15 for lunch", "Set Food budget to $150", "Get budget status")
                    suggestions.forEach { sug ->
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .clip(RoundedCornerShape(32.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(32.dp))
                                .clickable {
                                    if (zoyaState != ZoyaState.THINKING) {
                                        viewModel.processDirectText(sug)
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = sug,
                                color = Color.White.copy(alpha = 0.65f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Primary Bottom Sheet Drawer Slider Button
                Button(
                    onClick = { showDashboard = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF00F0FF).copy(alpha = 0.2f),
                        contentColor = Color(0xFF00F0FF)
                    ),
                    modifier = Modifier
                        .height(44.dp)
                        .border(1.dp, Color(0xFF00F0FF), RoundedCornerShape(22.dp)),
                    shape = RoundedCornerShape(22.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.List,
                        contentDescription = "Show Database List",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "VIEW SPENDING INTELLIGENCE",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
            }
        }

        // --- 4. The Sliding Intrusive Database Sheet Overlay ---
        if (showDashboard) {
            ModalBottomSheet(
                onDismissRequest = { showDashboard = false },
                containerColor = Color(0xFF0A0B14),
                dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) },
                modifier = Modifier
                    .fillMaxHeight(0.85f)
                    .testTag("dashboard_bottom_sheet")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp)
                ) {
                    // Header Status Controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "SPENDING LOGS",
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 2.sp
                        )

                        IconButton(
                            onClick = { showDashboard = false },
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss Sheet",
                                tint = Color.White
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Quick Actions Row (Manual Add, Manual Budget, Clear Cache DB)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { showManualExpenseDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF2A85)),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "", modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Log Item", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }

                        Button(
                            onClick = { showManualBudgetDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00F0FF)),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = "", modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Set Budget", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                        }

                        IconButton(
                            onClick = {
                                viewModel.clearAllData()
                                Toast.makeText(context, "Cleared logs", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "Clear logs", tint = Color.Red.copy(alpha = 0.7f))
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Budget Health Cards Segment
                    Text(
                        text = "BUDGET COVERAGE STATUS",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    if (budgets.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(60.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.03f))
                                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "No budget limits set yet. Speak/Configure one!",
                                color = Color.White.copy(alpha = 0.4f),
                                fontSize = 11.sp
                            )
                        }
                    } else {
                        // Display visual bars
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            budgets.forEach { limit ->
                                val totalCategorySpent = expenses
                                    .filter { it.category.equals(limit.category, ignoreCase = true) }
                                    .sumOf { it.amount }
                                val progress = if (limit.limitAmount > 0) totalCategorySpent / limit.limitAmount else 1.0
                                val percentString = String.format("%.0f%%", progress * 100)

                                val indicatorColor = when {
                                    progress >= 1.0 -> Color.Red
                                    progress >= 0.8 -> Color(0xFFFF9800) // Amber Warning
                                    else -> Color.Green
                                }

                                val bannerComment = when {
                                    progress >= 1.0 -> "BREACHED! Total spending exceeded limit!"
                                    progress >= 0.8 -> "Danger zone, you're close to maximum limit!"
                                    else -> "Progress under control."
                                }

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White.copy(alpha = 0.03f))
                                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                                        .padding(12.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "${getCategoryEmoji(limit.category)} ${limit.category.uppercase()}",
                                                color = Color.White,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = "$$totalCategorySpent / $${limit.limitAmount} ($percentString)",
                                                color = indicatorColor,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }

                                        // Progress Bar drawing
                                        LinearProgressIndicator(
                                            progress = { progress.coerceIn(0.0, 1.0).toFloat() },
                                            color = indicatorColor,
                                            trackColor = Color.White.copy(alpha = 0.1f),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(6.dp)
                                                .clip(CircleShape)
                                        )

                                        Text(
                                            text = bannerComment,
                                            color = indicatorColor.copy(alpha = 0.7f),
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    // Purchase list logs
                    Text(
                        text = "PURCHASE LEDGER ITEMS",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    if (expenses.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.03f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.ShoppingCart, contentDescription = "", tint = Color.White.copy(alpha = 0.12f), modifier = Modifier.size(36.dp))
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    "No items recorded yet babe. Log some!",
                                    color = Color.White.copy(alpha = 0.4f),
                                    fontSize = 12.sp
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            items(expenses) { exp ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color.White.copy(alpha = 0.04f))
                                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Bullet emoji category icon
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.05f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(getCategoryEmoji(exp.category), fontSize = 18.sp)
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = exp.description,
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = exp.category,
                                            color = Color.White.copy(alpha = 0.4f),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }

                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = "$${String.format("%.2f", exp.amount)}",
                                            color = Color(0xFFFF2A85),
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Black
                                        )
                                        
                                        IconButton(
                                            onClick = {
                                                viewModel.deleteExpense(exp)
                                            },
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "Delete item",
                                                tint = Color.Red.copy(alpha = 0.5f),
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }

        // --- 5. Custom Manual Log/Budget Setup Popups & Dialogs ---
        if (showManualExpenseDialog) {
            var inputAmt by remember { mutableStateOf("") }
            var inputDesc by remember { mutableStateOf("") }
            var selectedCat by remember { mutableStateOf("Food") }

            AlertDialog(
                onDismissRequest = { showManualExpenseDialog = false },
                containerColor = Color(0xFF0F1122),
                title = { Text("Record Expense Manual", color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = inputAmt,
                            onValueChange = { inputAmt = it },
                            label = { Text("Amount ($)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = inputDesc,
                            onValueChange = { inputDesc = it },
                            label = { Text("What did you buy?") },
                            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("Category:", color = Color.White.copy(alpha = 0.5f), fontSize = 11.sp)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val options = listOf("Food", "Transport", "Shopping", "Entertainment", "Bills", "Others")
                            LazyColumn(modifier = Modifier.height(100.dp)) {
                                items(options) { opt ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { selectedCat = opt }
                                            .background(if (selectedCat == opt) Color(0xFFFF2A85).copy(alpha = 0.2f) else Color.Transparent)
                                            .padding(6.dp)
                                    ) {
                                        Text(opt, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val amtDouble = inputAmt.toDoubleOrNull()
                            if (amtDouble != null && inputDesc.isNotBlank()) {
                                scope.launch {
                                    viewModel.onAddExpense(amtDouble, selectedCat, inputDesc)
                                    showManualExpenseDialog = false
                                }
                            } else {
                                Toast.makeText(context, "Fill in values", Toast.LENGTH_SHORT).show()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF2A85))
                    ) {
                        Text("Log")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showManualExpenseDialog = false }) {
                        Text("Cancel", color = Color.White.copy(alpha = 0.6f))
                    }
                }
            )
        }

        if (showManualBudgetDialog) {
            var inputAmt by remember { mutableStateOf("") }
            var selectedCat by remember { mutableStateOf("Food") }

            AlertDialog(
                onDismissRequest = { showManualBudgetDialog = false },
                containerColor = Color(0xFF0F1122),
                title = { Text("Configure Budget Limit", color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = inputAmt,
                            onValueChange = { inputAmt = it },
                            label = { Text("Monthly Limit Amount ($)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("Category Target:", color = Color.White.copy(alpha = 0.5f), fontSize = 11.sp)
                        val options = listOf("Food", "Transport", "Shopping", "Entertainment", "Bills", "Others")
                        LazyColumn(modifier = Modifier.height(100.dp)) {
                            items(options) { opt ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectedCat = opt }
                                        .background(if (selectedCat == opt) Color(0xFF00F0FF).copy(alpha = 0.2f) else Color.Transparent)
                                        .padding(6.dp)
                                ) {
                                    Text(opt, color = Color.White)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val amtDouble = inputAmt.toDoubleOrNull()
                            if (amtDouble != null) {
                                scope.launch {
                                    viewModel.onSetBudgetLimit(selectedCat, amtDouble)
                                    showManualBudgetDialog = false
                                }
                            } else {
                                Toast.makeText(context, "Enter numeric bounds", Toast.LENGTH_SHORT).show()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00F0FF))
                    ) {
                        Text("Configure", color = Color.Black)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showManualBudgetDialog = false }) {
                        Text("Cancel", color = Color.White.copy(alpha = 0.6f))
                    }
                }
            )
        }
    }
}

@Composable
fun VoiceWaveform(amplitude: Float, modifier: Modifier = Modifier) {
    val waveCount = 9
    val infiniteTransition = rememberInfiniteTransition(label = "wave")
    val animOffsets = (0 until waveCount).map { i ->
        infiniteTransition.animateFloat(
            initialValue = 0.15f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 350 + i * 80, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "offset_$i"
        )
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
    ) {
        for (i in 0 until waveCount) {
            val baseHeight = 12.dp
            val maxHeight = 90.dp
            // Translate decibel amplitude levels nicely (e.g. coerce sound db ranges index bounds)
            val normalizedAmp = (amplitude + 2f).coerceIn(0f, 15f) / 15f
            val finalHeight = baseHeight + (maxHeight - baseHeight) * animOffsets[i].value * normalizedAmp

            Box(
                modifier = Modifier
                    .width(6.dp)
                    .height(finalHeight)
                    .clip(RoundedCornerShape(3.dp))
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFFFF2A85),
                                Color(0xFF00F0FF)
                            )
                        )
                    )
            )
        }
    }
}

// Helpers for database items deletion and emojis mapping
private fun getCategoryEmoji(category: String): String {
    return when (category.trim().lowercase()) {
        "food" -> "🍔"
        "transport" -> "🚕"
        "shopping" -> "🛍️"
        "entertainment" -> "🎬"
        "bills" -> "💳"
        else -> "📦"
    }
}
