package org.tensorflow.lite.examples.facerecognition;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.ToneGenerator;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.util.Log;
import android.util.Size;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraInfo;
import androidx.camera.core.CameraInfoUnavailableException;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import com.vuzix.sdk.speechrecognitionservice.VuzixSpeechClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import androidx.appcompat.widget.Toolbar;

public class MainActivity extends AppCompatActivity implements ImageAnalysis.Analyzer, TextToSpeech.OnInitListener {

    private static final String TAG = "FaceRecognition";
    private static final int REQUEST_CODE_PERMISSIONS = 10;
    private static final String[] REQUIRED_PERMISSIONS = {Manifest.permission.CAMERA, Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN};
    private static final String[] REQUIRED_BLUETOOTH_PERMISSIONS = {Manifest.permission.BLUETOOTH_CONNECT};

    private PreviewView previewView;
    private TextView resultText;
    private BoundingBoxOverlay boundingBoxOverlay;
    private ExecutorService cameraExecutor;
    private ImageCapture imageCapture;
    private OkHttpClient httpClient;
    private String email;
    private String customerId;
    private String backendUrl = "https://face-recognition-backend-762803516382.europe-west1.run.app/predict";
    private boolean isProcessing = false;
    private Handler mainHandler;
    private TextToSpeech textToSpeech;
    private boolean isTTSReady = false;
    private String lastSpokenText = "";
    private boolean allowTTSAnnouncements = false;
    private long appStartTime;
    private static final long INITIAL_SILENCE_DURATION = 0;
    private boolean hasDetectedFaceOnce = false;
    private boolean isCameraReady = false;
    private VuzixSpeechClient vuzixSpeechClient;
    private MediaPlayer mediaPlayerMicOn;
    private MediaPlayer mediaPlayerMicOff;
    private ImageView microphoneImage;
    private ToneGenerator toneGenerator;
    private ImageView bt;
    private TextView datetimeText;
    private TextView batteryStatus;
    private ImageView wifiSymbol;
    private ImageView batteryImage;
    private SimpleDateFormat sdf = new SimpleDateFormat("dd MMMM yyyy HH:mm:ss", Locale.getDefault());
    private Button logoutButton;
    private AlertDialog logoutDialog;
    private AlertDialog currentLogoutDialog = null;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean suppressExitTTS = false;
    private boolean isLoggingOut = false;
    private Camera camera;
    private ProcessCameraProvider cameraProvider;
    private boolean hasAnnouncedReady = false;
    private Runnable inactivityRunnable;
    private static final long INACTIVITY_TIMEOUT = 2 * 60 * 1000; // 2 minutes in milliseconds
    private Handler inactivityHandler = new Handler(Looper.getMainLooper());
    private boolean isUserActive = false;
    private long lastActivityTime = 0;

    private final Handler autoReturnHandler = new Handler(Looper.getMainLooper());
    private final Runnable autoReturnRunnable = new Runnable() {
        @Override
        public void run() {
            Log.d(TAG, "⏰ autoReturnRunnable fired — closing app now");
            if (textToSpeech != null && !textToSpeech.isSpeaking()) {
                textToSpeech.speak("सेवा में वापस जा रहे हैं", TextToSpeech.QUEUE_FLUSH, null, "AUTO_RETURN");
            }
            finish();
        }
    };


    private void scheduleAutoReturn() {
        // Remove any previous callbacks (just in case)
        autoReturnHandler.removeCallbacks(autoReturnRunnable);
        // Post the runnable to run 2 minutes (120_000 ms) later
        autoReturnHandler.postDelayed(autoReturnRunnable, 2 * 60 * 1000);
    }
    private final BroadcastReceiver wakeWordReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            new Thread(() -> {
                Bundle extras = intent.getExtras();
                if (extras != null) {
                    final boolean isRecognizerActive = extras.getBoolean(VuzixSpeechClient.RECOGNIZER_ACTIVE_BOOL_EXTRA, false);
                    Log.d(TAG, "Wake word receiver: isRecognizerActive = " + isRecognizerActive);
                    runOnUiThread(() -> {
                        if (isRecognizerActive) {
                            playMicOnSound();
                            if (microphoneImage != null) {
                                microphoneImage.setImageResource(R.drawable.icon_mic_on);
                            }
                        } else {
                            playMicOffSound();
                            if (microphoneImage != null) {
                                microphoneImage.setImageResource(R.drawable.icon_mic);
                            }
                        }
                    });
                }
            }).start();
        }
    };

    private void playMicOnSound() {
        try {
            if (mediaPlayerMicOn != null) {
                if (mediaPlayerMicOn.isPlaying()) {
                    mediaPlayerMicOn.stop();
                    mediaPlayerMicOn.prepare();
                }
                mediaPlayerMicOn.start();
                Log.d(TAG, "Mic ON sound started successfully");
            } else {
                Log.e(TAG, "mediaPlayerMicOn is null");
            }
        } catch (Exception e) {
            Log.e(TAG, "Error playing mic ON sound", e);
        }
    }

    private void playMicOffSound() {
        try {
            if (mediaPlayerMicOff != null) {
                if (mediaPlayerMicOff.isPlaying()) {
                    mediaPlayerMicOff.stop();
                    mediaPlayerMicOff.prepare();
                }
                mediaPlayerMicOff.start();
                Log.d(TAG, "Mic OFF sound started successfully");
            } else {
                Log.e(TAG, "mediaPlayerMicOff is null");
            }
        } catch (Exception e) {
            Log.e(TAG, "Error playing mic OFF sound", e);
        }
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        // reset the 2-minute countdown whenever the user touches/interacts
        scheduleAutoReturn();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        isLoggingOut = false;
        createUI();
        scheduleAutoReturn();

        try {
            vuzixSpeechClient = new VuzixSpeechClient(this);
            vuzixSpeechClient.insertWakeWordPhrase("hello seva");
        // Hindi feature-APK aliases. English phrases remain enabled.
        try { vuzixSpeechClient.insertWakeWordPhrase("नमस्ते सेवा"); } catch (Exception e) { Log.w(TAG, "Hindi wake phrase unsupported", e); }
        try { vuzixSpeechClient.insertKeycodePhrase("वापस जाओ", KeyEvent.KEYCODE_E); } catch (Exception e) { Log.w(TAG, "Hindi speech phrase unsupported", e); }
        try { vuzixSpeechClient.insertKeycodePhrase("चेहरा जोड़ो", KeyEvent.KEYCODE_A); } catch (Exception e) { Log.w(TAG, "Hindi speech phrase unsupported", e); }
        try { vuzixSpeechClient.insertKeycodePhrase("चेहरा हटाओ", KeyEvent.KEYCODE_B); } catch (Exception e) { Log.w(TAG, "Hindi speech phrase unsupported", e); }
        try { vuzixSpeechClient.insertKeycodePhrase("हाँ", KeyEvent.KEYCODE_Y); } catch (Exception e) { Log.w(TAG, "Hindi speech phrase unsupported", e); }
        try { vuzixSpeechClient.insertKeycodePhrase("नहीं", KeyEvent.KEYCODE_Z); } catch (Exception e) { Log.w(TAG, "Hindi speech phrase unsupported", e); }
            vuzixSpeechClient.insertKeycodePhrase("Go Back", KeyEvent.KEYCODE_E);
            vuzixSpeechClient.insertKeycodePhrase("Go Home", KeyEvent.KEYCODE_E);
            vuzixSpeechClient.insertKeycodePhrase("go Home", KeyEvent.KEYCODE_E);
            vuzixSpeechClient.insertKeycodePhrase("go back", KeyEvent.KEYCODE_E);
            vuzixSpeechClient.insertKeycodePhrase("Home", KeyEvent.KEYCODE_E);
            vuzixSpeechClient.insertKeycodePhrase("back", KeyEvent.KEYCODE_E);
            vuzixSpeechClient.deletePhrase("Okay");
            vuzixSpeechClient.deletePhrase("Close");
            vuzixSpeechClient.deletePhrase("speech settings");
            vuzixSpeechClient.deletePhrase("Hello Vuzix");
            vuzixSpeechClient.deletePhrase("Hello Blade");
            vuzixSpeechClient.insertKeycodePhrase("battery status", KeyEvent.KEYCODE_P);
            vuzixSpeechClient.insertKeycodePhrase("battery", KeyEvent.KEYCODE_P);
            vuzixSpeechClient.insertKeycodePhrase("battery percentage", KeyEvent.KEYCODE_P);
            vuzixSpeechClient.insertKeycodePhrase("wifi status", KeyEvent.KEYCODE_Q);
            vuzixSpeechClient.insertKeycodePhrase("wifi", KeyEvent.KEYCODE_Q);
            vuzixSpeechClient.insertKeycodePhrase("Bluetooth status", KeyEvent.KEYCODE_S);
            vuzixSpeechClient.insertKeycodePhrase("Bluetooth", KeyEvent.KEYCODE_S);
            vuzixSpeechClient.insertKeycodePhrase("Add Face", KeyEvent.KEYCODE_A);
            vuzixSpeechClient.insertKeycodePhrase("Delete Face", KeyEvent.KEYCODE_B);
            vuzixSpeechClient.insertKeycodePhrase("Where am I", KeyEvent.KEYCODE_W);
            vuzixSpeechClient.insertKeycodePhrase("Enable Touchpad", KeyEvent.KEYCODE_M);
            vuzixSpeechClient.insertKeycodePhrase("Disable Touchpad", KeyEvent.KEYCODE_N);
            vuzixSpeechClient.insertKeycodePhrase("yes", KeyEvent.KEYCODE_Y);
            vuzixSpeechClient.insertKeycodePhrase("no", KeyEvent.KEYCODE_Z);
            vuzixSpeechClient.insertKeycodePhrase("Date", KeyEvent.KEYCODE_A);
            vuzixSpeechClient.insertKeycodePhrase("Time", KeyEvent.KEYCODE_B);
            vuzixSpeechClient.insertKeycodePhrase("logout", KeyEvent.KEYCODE_L);


            View decorView = getWindow().getDecorView();
            decorView.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            Toolbar toolbar = findViewById(R.id.custom_toolbar); // Make sure the ID matches the one in the XML file
            setSupportActionBar(toolbar);
            if (getSupportActionBar() != null) {
                getSupportActionBar().setDisplayShowTitleEnabled(false);
            }
            toneGenerator = new ToneGenerator(AudioManager.STREAM_MUSIC, ToneGenerator.MAX_VOLUME);
            datetimeText = toolbar.findViewById(R.id.datetime_text);
            batteryStatus = toolbar.findViewById(R.id.battery_status);
            wifiSymbol = toolbar.findViewById(R.id.wifi_symbol);
            microphoneImage = toolbar.findViewById(R.id.mic_icon);
            batteryImage = toolbar.findViewById(R.id.battery_icon);
            bt = toolbar.findViewById(R.id.bluetooth);

            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_POWER_CONNECTED);
            filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
            filter.addAction(Intent.ACTION_BATTERY_CHANGED);
            registerReceiver(batteryReceiver, filter);
            registerReceiver(connectivityReceiver, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
            registerReceiver(bluetoothReceiver, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
            new Handler().post(updateTimeRunnable);
        } catch (Exception e) {
            e.printStackTrace();
        }

        IntentFilter shutdownFilter = new IntentFilter(Intent.ACTION_SHUTDOWN);
        registerReceiver(shutdownReceiver, shutdownFilter);

        mediaPlayerMicOn = MediaPlayer.create(this, R.raw.mic_on);
        mediaPlayerMicOff = MediaPlayer.create(this, R.raw.mic_off);

        appStartTime = System.currentTimeMillis();

        if (!checkAuthentication()) {
            return;
        }
        isLoggingOut = false;
        createUI();
        initializeComponents();
        initializeTTS();

        cameraExecutor = Executors.newSingleThreadExecutor();
        mainHandler = new Handler(Looper.getMainLooper());

        mainHandler.postDelayed(() -> {
            Log.d(TAG, "TTS announcements now enabled");
            checkAndAnnounceAppReady(); // Call the unified check
        }, INITIAL_SILENCE_DURATION);

        if (allPermissionsGranted()) {
            startCamera();
        } else {
            ActivityCompat.requestPermissions(this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS);
        }
    }

    private final BroadcastReceiver shutdownReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SHUTDOWN.equals(intent.getAction())) {
                if (textToSpeech != null && isTTSReady) {
                    textToSpeech.speak(
                            "Shutting down",
                            TextToSpeech.QUEUE_FLUSH,
                            null,
                            "SHUTDOWN"
                    );
                }
            }
        }
    };

    private final Runnable updateTimeRunnable = new Runnable() {
        @Override
        public void run() {
            // — TIME —
            String hhmm = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
            datetimeText.setText(hhmm);

            // — BATTERY LEVEL & ICON —
            IntentFilter ifl = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent batt = registerReceiver(null, ifl);
            int level = (batt == null ? 0 : batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1));
            batteryStatus.setText(level + "%");
            // choose icon based on level:
            if (level >= 90) batteryImage.setImageResource(R.drawable.icon_battery100);
            else if (level >= 60) batteryImage.setImageResource(R.drawable.icon_battery60);
            else if (level >= 30) batteryImage.setImageResource(R.drawable.icon_battery40);
            else batteryImage.setImageResource(R.drawable.icon_battery20);

            // — WIFI SIGNAL —
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo wi = cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI);
            if (wi != null && wi.isConnected()) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                int bars = WifiManager.calculateSignalLevel(wm.getConnectionInfo().getRssi(), 4);
                switch (bars) {
                    case 0:
                        wifiSymbol.setImageResource(R.drawable.icon_wifi60_blue);
                        break;
                    case 1:
                        wifiSymbol.setImageResource(R.drawable.icon_wifi30_blue);
                        break;
                    default:
                        wifiSymbol.setImageResource(R.drawable.icon_wifi100);
                        break;
                }
            } else {
                wifiSymbol.setImageResource(R.drawable.wifi_error_blue);
            }

            // — BLUETOOTH STATE —
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba != null && ba.isEnabled()) {
                if (ContextCompat.checkSelfPermission(
                        MainActivity.this,
                        Manifest.permission.BLUETOOTH_CONNECT)
                        == PackageManager.PERMISSION_GRANTED) {
                    // TODO: Consider calling
                    //    ActivityCompat#requestPermissions
                    // here to request the missing permissions, and then overriding
                    //   public void onRequestPermissionsResult(int requestCode, String[] permissions,
                    //                                          int[] grantResults)
                    // to handle the case where the user grants the permission. See the documentation
                    // for ActivityCompat#requestPermissions for more details.
                    return;
                }
                int hs = ba.getProfileConnectionState(BluetoothProfile.HEADSET);
                int a2 = ba.getProfileConnectionState(BluetoothProfile.A2DP);
                if (hs == BluetoothProfile.STATE_CONNECTED || a2 == BluetoothProfile.STATE_CONNECTED) {

                    bt.setImageResource(R.drawable.icon_bt);
                }
            } else {
                bt.setImageResource(R.drawable.icon_btoff);
            }

            // reschedule
            handler.postDelayed(this, 1000);
        }
    };


    private final BroadcastReceiver bluetoothReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (bt != null) {
                if (state == BluetoothAdapter.STATE_ON) {
                    bt.setImageResource(R.drawable.icon_bt);
                } else if (state == BluetoothAdapter.STATE_OFF) {
                    bt.setImageResource(R.drawable.icon_btoff);
                }
            }
        }
    };

    private final BroadcastReceiver connectivityReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo activeNetwork = cm.getActiveNetworkInfo();
            boolean isConnected = activeNetwork != null && activeNetwork.isConnectedOrConnecting();
            WifiManager wifiManager = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);

            if (wifiSymbol != null) {
                if (wifiManager.isWifiEnabled()) {
                    if (isConnected && activeNetwork.getType() == ConnectivityManager.TYPE_WIFI) {
                        int numberOfLevels = 4;
                        WifiInfo wifiInfo = wifiManager.getConnectionInfo();
                        int level = WifiManager.calculateSignalLevel(wifiInfo.getRssi(), numberOfLevels);
                        switch (level) {
                            case 0:
                                wifiSymbol.setImageResource(R.drawable.wifi_error_blue);
                                break;
                            case 1:
                                wifiSymbol.setImageResource(R.drawable.icon_wifi30_blue);
                                break;
                            case 2:
                                wifiSymbol.setImageResource(R.drawable.icon_wifi60_blue);
                                break;
                            case 3:
                                wifiSymbol.setImageResource(R.drawable.icon_wifi100);
                                break;
                            default:
                                wifiSymbol.setImageResource(R.drawable.wifi_error_blue);
                                break;
                        }
                    } else {
                        wifiSymbol.setImageResource(R.drawable.wifi_error_blue);
                    }
                } else {
                    wifiSymbol.setImageResource(R.drawable.wifi_error_blue);
                }
            }
        }
    };

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            if (batteryStatus != null) {
                batteryStatus.setText(level + "%");
            }
            String action = intent.getAction();
            if (action != null && batteryImage != null) {
                if (action.equals(Intent.ACTION_POWER_CONNECTED)) {
                    if (textToSpeech != null && isTTSReady) {
                        textToSpeech.speak("डिवाइस चार्ज हो रहा है", TextToSpeech.QUEUE_FLUSH, null, "CHARGING_STATUS");
                    }
                    batteryImage.setImageResource(getBatteryChargeResource());
                } else if (action.equals(Intent.ACTION_POWER_DISCONNECTED)) {
                    if (textToSpeech != null && isTTSReady) {
                        textToSpeech.speak("चार्जिंग बंद हो गई है", TextToSpeech.QUEUE_FLUSH, null, "CHARGING_STATUS");
                    }
                    batteryImage.setImageResource(getBatteryImageResource());
                }
            }
        }
    };

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        Log.d(TAG, "Key pressed: " + keyCode);


        // Original key handling for non-dialog cases
        switch (keyCode) {
            case KeyEvent.KEYCODE_E:
                Log.d(TAG, "Go Back command triggered");
                speakText("सेवा में वापस जा रहे हैं");
                finish();
                return true;
            case KeyEvent.KEYCODE_L:
                Log.d(TAG, "Logout command triggered");
                handleLogout();
                return true;
            case KeyEvent.KEYCODE_H:
                Log.d(TAG, "Go Home command triggered");
                speakText("सेवा में वापस जा रहे हैं");
                finish();
                return true;
            case KeyEvent.KEYCODE_P:
                Log.d(TAG, "Battery status command triggered");
                handleBatteryStatus();
                return true;
            case KeyEvent.KEYCODE_A:
                Log.d(TAG, "date command triggered");
                handleDateCommand();
                return true;
            case KeyEvent.KEYCODE_Q:
                Log.d(TAG, "wifi command triggered");
                handleWifiStatus();
                return true;
            case KeyEvent.KEYCODE_B:
                Log.d(TAG, "time command triggered");
                handleTimeCommand();
                return true;
            case KeyEvent.KEYCODE_S:
                Log.d(TAG, "Bluetooth status command triggered");
                handleBluetoothStatus();
                return true;
            case KeyEvent.KEYCODE_W:
                Log.d(TAG, "Where am I command triggered");
                if (textToSpeech != null && isTTSReady) {
                    textToSpeech.speak("आप चेहरा पहचानें फीचर में हैं", TextToSpeech.QUEUE_FLUSH, null, "Face Recognition");
                }
                return true;
            default:
                Log.d(TAG, "Unhandled key: " + keyCode);
                return super.onKeyDown(keyCode, event);
        }
    }

    // Helper method to get the currently showing dialog
    private AlertDialog getCurrentDialog() {
        return currentLogoutDialog;
    }
    private void initInactivityTimer() {
        inactivityRunnable = new Runnable() {
            @Override
            public void run() {
                long currentTime = System.currentTimeMillis();
                long timeSinceLastActivity = currentTime - lastActivityTime;

                if (timeSinceLastActivity >= INACTIVITY_TIMEOUT) {
                    // App has been inactive for the specified time
                    handleInactivityTimeout();
                } else {
                    // Check again after remaining time
                    long remainingTime = INACTIVITY_TIMEOUT - timeSinceLastActivity;
                    inactivityHandler.postDelayed(this, remainingTime);
                }
            }
        };

        resetInactivityTimer();
    }

    private void resetInactivityTimer() {
        lastActivityTime = System.currentTimeMillis();
        isUserActive = true;

        // Cancel any existing timer
        inactivityHandler.removeCallbacks(inactivityRunnable);

        // Start new timer
        inactivityHandler.postDelayed(inactivityRunnable, INACTIVITY_TIMEOUT);
    }

    // Method to handle inactivity timeout
    // Method to handle inactivity timeout
    private void handleInactivityTimeout() {
        // Stop any ongoing speech
        if (textToSpeech != null && textToSpeech.isSpeaking()) {
            textToSpeech.stop();
        }

        // Speak exit message
        if (textToSpeech != null && isTTSReady) {
            textToSpeech.speak(
                    "Exiting app due to inactivity to save battery",
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "INACTIVITY_EXIT"
            );

            // Wait a moment for TTS to start, then exit
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                finishAndRemoveTask(); // closes the app completely
            }, 2000); // 2 sec delay for TTS
        } else {
            finishAndRemoveTask();
        }
    }


    // Override user interaction methods to reset timer


    @Override
    public boolean onTouchEvent(MotionEvent event) {
        resetInactivityTimer();
        return super.onTouchEvent(event);
    }

    // Replace the existing showLogoutConfirmationDialog method with this:
    private void showLogoutConfirmationDialog() {
        if (isFinishing() || isDestroyed()) {
            Log.w(TAG, "Activity is finishing or destroyed, skipping dialog");
            return;
        }
        if (currentLogoutDialog != null && currentLogoutDialog.isShowing()) {
            currentLogoutDialog.dismiss();
        }

        currentLogoutDialog = new AlertDialog.Builder(this)
                .setTitle("Confirm Logout")
                .setMessage("Are you sure you want to logout?")
                .setPositiveButton("हाँ", null)
                .setNegativeButton("नहीं", null)
                .setCancelable(true)
                .setOnCancelListener(d -> {
                    speakText("लॉग आउट रद्द किया गया");
                    currentLogoutDialog = null;
                })
                .create();

        currentLogoutDialog.setOnShowListener(dialogInterface -> {
            Button positiveButton = currentLogoutDialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Button negativeButton = currentLogoutDialog.getButton(AlertDialog.BUTTON_NEGATIVE);

            // Handle Yes button
            positiveButton.setOnClickListener(view -> {
                speakText("लॉग आउट किया जा रहा है। फिर लॉग इन करने के लिए क्यू आर स्कैन करें।");
                performLogout();
                currentLogoutDialog = null;
            });

            // Handle No button
            negativeButton.setOnClickListener(view -> {
                speakText("लॉग आउट रद्द किया गया");
                currentLogoutDialog.dismiss();
                currentLogoutDialog = null;
            });

            // Add focus listeners for hover
            positiveButton.setOnFocusChangeListener((view, hasFocus) -> {
                if (hasFocus) {
                    speakText("हाँ");
                }
            });

            negativeButton.setOnFocusChangeListener((view, hasFocus) -> {
                if (hasFocus) {
                    speakText("नहीं");
                }
            });

            // Add touch listeners for hover-like behavior
            positiveButton.setOnTouchListener((view, event) -> {
                if (event.getAction() == MotionEvent.ACTION_HOVER_ENTER) {
                    speakText("हाँ");
                }
                return false;
            });

            negativeButton.setOnTouchListener((view, event) -> {
                if (event.getAction() == MotionEvent.ACTION_HOVER_ENTER) {
                    speakText("नहीं");
                }
                return false;
            });
        });

        // Add key listener to handle voice commands directly
        currentLogoutDialog.setOnKeyListener((dialog, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_Y) {
                    speakText("हाँ");
                    speakText("लॉग आउट किया जा रहा है। फिर लॉग इन करने के लिए क्यू आर स्कैन करें।");
                    performLogout();
                    currentLogoutDialog.dismiss();
                    currentLogoutDialog = null;
                    return true;
                } else if (keyCode == KeyEvent.KEYCODE_Z) {
                    speakText("नहीं");
                    speakText("लॉग आउट रद्द किया गया");
                    currentLogoutDialog.dismiss();
                    currentLogoutDialog = null;
                    return true;
                }
            }
            return false;
        });

        currentLogoutDialog.show();
        speakText("क्या आप लॉग आउट करना चाहते हैं? हाँ या नहीं बोलें।");
    }

    private int getBatteryChargeResource() {
        IntentFilter ifilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        Intent batteryStatusIntent = this.registerReceiver(null, ifilter);
        int level = batteryStatusIntent != null ? batteryStatusIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) : -1;

        if (level >= 100) {
            return R.drawable.icon_battery100charging;
        } else if (level >= 80) {
            return R.drawable.icon_battery80charging;
        } else if (level >= 60) {
            return R.drawable.icon_battery60_charging;
        } else if (level >= 40) {
            return R.drawable.icon_battery40_charging;
        } else {
            return R.drawable.icon_battery20_charging;
        }
    }

    private int getBatteryImageResource() {
        IntentFilter ifilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        Intent batteryStatusIntent = this.registerReceiver(null, ifilter);
        int level = batteryStatusIntent != null ? batteryStatusIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) : -1;

        if (level == 100) {
            return R.drawable.icon_battery100;
        } else if (level >= 80) {
            return R.drawable.icon_battery80;
        } else if (level >= 60) {
            return R.drawable.icon_battery60;
        } else if (level >= 40) {
            return R.drawable.icon_battery40;
        } else {
            return R.drawable.icon_battery20;
        }
    }

    private void createUI() {
        previewView = findViewById(R.id.preview_view);
        previewView.setScaleType(PreviewView.ScaleType.FIT_CENTER);

        resultText = findViewById(R.id.result_text);
        logoutButton = findViewById(R.id.logout_button);
        logoutButton.setOnClickListener(v -> handleLogout());
        Toolbar toolbar = findViewById(R.id.custom_toolbar);
        setSupportActionBar(toolbar);
        datetimeText = toolbar.findViewById(R.id.datetime_text);
        handler.post(updateTimeRunnable);

        if (toolbar != null) {
            datetimeText = toolbar.findViewById(R.id.datetime_text);
            batteryStatus = toolbar.findViewById(R.id.battery_status);
            wifiSymbol = toolbar.findViewById(R.id.wifi_symbol);
            microphoneImage = toolbar.findViewById(R.id.mic_icon);
            batteryImage = toolbar.findViewById(R.id.battery_icon);
            bt = toolbar.findViewById(R.id.bluetooth);

            // ✅ Start the clock
            handler.post(updateTimeRunnable);

            // ✅ Register your receivers
            registerReceiver(batteryReceiver,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            registerReceiver(connectivityReceiver,
                    new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
            registerReceiver(bluetoothReceiver,
                    new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
        }
    }

    private void handleLogout() {
        hasAnnouncedReady = false;
        isLoggingOut = true;
        final boolean oldAllow = allowTTSAnnouncements;
        allowTTSAnnouncements = true; // Enable TTS for the dialog

        if (textToSpeech != null) {
            textToSpeech.stop();
        }

        showLogoutConfirmationDialog();

        // Restore the original TTS state after dialog is dismissed
        new Handler().postDelayed(() -> allowTTSAnnouncements = oldAllow, 1000);
    }

    private void handleDateCommand() {
        new Thread(() -> {
            java.text.SimpleDateFormat dateFormat = new java.text.SimpleDateFormat("dd MMMM yyyy");
            String currentDate = dateFormat.format(new java.util.Date());
            runOnUiThread(() -> {
                if (textToSpeech != null && isTTSReady) {
                    if (textToSpeech.isSpeaking()) {
                        textToSpeech.stop();
                    }
                    textToSpeech.speak(currentDate, TextToSpeech.QUEUE_FLUSH, null, null);
                }
            });
        }).start();
    }

    private void handleTimeCommand() {
        new Thread(() -> {
            java.text.DateFormat timeFormat = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT);
            String currentTime = timeFormat.format(new java.util.Date());
            runOnUiThread(() -> {
                if (textToSpeech != null && isTTSReady) {
                    if (textToSpeech.isSpeaking()) {
                        textToSpeech.stop();
                    }
                    textToSpeech.speak("अभी समय " + currentTime, TextToSpeech.QUEUE_FLUSH, null, null);
                }
            });
        }).start();
    }

    protected void handleWifiStatus() {
        new Thread(() -> {
            try {
                WifiManager wifiManager = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                final String message;
                if (wifiManager == null) {
                    message = "वाई फ़ाई उपलब्ध नहीं है";
                } else if (!wifiManager.isWifiEnabled()) {
                    message = "वाई फ़ाई बंद है";
                } else {
                    NetworkInfo networkInfo = cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI);
                    if (networkInfo != null && networkInfo.isConnected()) {
                        message = "वाई फ़ाई नेटवर्क से जुड़ा है";
                    } else {
                        message = "वाई फ़ाई चालू है लेकिन नेटवर्क से नहीं जुड़ा है";
                    }
                }
                runOnUiThread(() -> {
                    try {
                        if (textToSpeech != null && isTTSReady) {
                            if (textToSpeech.isSpeaking()) {
                                textToSpeech.stop();
                            }
                            textToSpeech.speak(message, TextToSpeech.QUEUE_FLUSH, null, "WIFI_STATUS");
                            Log.d(TAG, "WiFi status spoken: " + message);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error speaking WiFi status", e);
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "वाई फ़ाई की स्थिति पता नहीं चल सकी", e);
                runOnUiThread(() -> {
                    try {
                        if (textToSpeech != null && isTTSReady) {
                            textToSpeech.speak("वाई फ़ाई की स्थिति पता नहीं चल सकी", TextToSpeech.QUEUE_FLUSH, null, "WIFI_ERROR");
                        }
                    } catch (Exception ex) {
                        Log.e(TAG, "Error speaking WiFi error", ex);
                    }
                });
            }
        }).start();
    }

    protected void handleBluetoothStatus() {
        new Thread(() -> {
            try {
                BluetoothManager bluetoothManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
                final String message;
                if (bluetoothManager == null) {
                    message = "इस डिवाइस में ब्लूटूथ उपलब्ध नहीं है";
                } else {
                    BluetoothAdapter bluetoothAdapter = bluetoothManager.getAdapter();
                    if (bluetoothAdapter == null) {
                        message = "इस डिवाइस में ब्लूटूथ उपलब्ध नहीं है";
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                            ActivityCompat.requestPermissions(MainActivity.this, REQUIRED_BLUETOOTH_PERMISSIONS, REQUEST_CODE_PERMISSIONS);
                            message = "ब्लूटूथ की अनुमति नहीं मिली";
                        } else {
                            message = getBluetoothStatusMessage(bluetoothAdapter);
                        }
                    } else {
                        if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.BLUETOOTH) != PackageManager.PERMISSION_GRANTED) {
                            ActivityCompat.requestPermissions(MainActivity.this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS);
                            message = "ब्लूटूथ की अनुमति नहीं मिली";
                        } else {
                            message = getBluetoothStatusMessage(bluetoothAdapter);
                        }
                    }
                }
                runOnUiThread(() -> {
                    try {
                        if (textToSpeech != null && isTTSReady) {
                            if (textToSpeech.isSpeaking()) {
                                textToSpeech.stop();
                            }
                            textToSpeech.speak(message, TextToSpeech.QUEUE_FLUSH, null, "BLUETOOTH_STATUS");
                            Log.d(TAG, "Bluetooth status spoken: " + message);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error speaking Bluetooth status", e);
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "ब्लूटूथ की स्थिति पता नहीं चल सकी", e);
                runOnUiThread(() -> {
                    try {
                        if (textToSpeech != null && isTTSReady) {
                            textToSpeech.speak("ब्लूटूथ की स्थिति पता नहीं चल सकी", TextToSpeech.QUEUE_FLUSH, null, "BLUETOOTH_ERROR");
                        }
                    } catch (Exception ex) {
                        Log.e(TAG, "Error speaking Bluetooth error", ex);
                    }
                });
            }
        }).start();
    }

    private String getBluetoothStatusMessage(BluetoothAdapter bluetoothAdapter) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                return "ब्लूटूथ की अनुमति नहीं मिली";
            }
            if (bluetoothAdapter.isEnabled()) {
                try {
                    if (bluetoothAdapter.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothAdapter.STATE_CONNECTED ||
                            bluetoothAdapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothAdapter.STATE_CONNECTED) {
                        return "Bluetooth is connected to a device";
                    } else {
                        return "Bluetooth is turned on but not connected to any device";
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Could not check Bluetooth connection status", e);
                    return "Bluetooth is turned on";
                }
            } else {
                return "ब्लूटूथ बंद है";
            }
        } catch (Exception e) {
            Log.e(TAG, "Error checking Bluetooth adapter status", e);
            return "Bluetooth status unknown";
        }
    }

    private void handleBatteryStatus() {
        new Thread(() -> {
            try {
                final String message;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    BatteryManager batteryManager = (BatteryManager) getSystemService(BATTERY_SERVICE);
                    if (batteryManager != null) {
                        int batteryLevel = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                        if (batteryLevel >= 0) {
                            message = "बैटरी " + batteryLevel + " प्रतिशत है";
                        } else {
                            message = "बैटरी का स्तर पता नहीं चल सका";
                        }
                    } else {
                        message = "बैटरी सेवा उपलब्ध नहीं है";
                    }
                } else {
                    IntentFilter ifilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
                    Intent batteryStatusIntent = registerReceiver(null, ifilter);
                    if (batteryStatusIntent != null) {
                        int level = batteryStatusIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                        int scale = batteryStatusIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                        if (level >= 0 && scale > 0) {
                            int batteryPct = (int) ((level / (float) scale) * 100);
                            message = "बैटरी " + batteryPct + " प्रतिशत है";
                        } else {
                            message = "बैटरी का स्तर पता नहीं चल सका";
                        }
                    } else {
                        message = "बैटरी की स्थिति जाँची नहीं जा सकी";
                    }
                }
                runOnUiThread(() -> {
                    try {
                        if (textToSpeech != null && isTTSReady) {
                            if (textToSpeech.isSpeaking()) {
                                textToSpeech.stop();
                            }
                            textToSpeech.speak(message, TextToSpeech.QUEUE_FLUSH, null, "BATTERY_STATUS");
                            Log.d(TAG, "Battery status spoken: " + message);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error speaking battery status", e);
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "बैटरी की स्थिति पता नहीं चल सकी", e);
                runOnUiThread(() -> {
                    try {
                        if (textToSpeech != null && isTTSReady) {
                            textToSpeech.speak("बैटरी की स्थिति पता नहीं चल सकी", TextToSpeech.QUEUE_FLUSH, null, "BATTERY_ERROR");
                        }
                    } catch (Exception ex) {
                        Log.e(TAG, "Error speaking battery error", ex);
                    }
                });
            }
        }).start();
    }

    private boolean allPermissionsGranted() {
        for (String permission : REQUIRED_PERMISSIONS) {
            if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    private void performLogout() {
        hasAnnouncedReady = false;
        // Set flag
        isLoggingOut = true;
        isCameraReady = false;

        // Clear session
        SharedPreferences prefs = getSharedPreferences("UserPrefs", MODE_PRIVATE);
        prefs.edit().clear().apply();

        // Restart login activity after delay
        new Handler().postDelayed(() -> {
            Toast.makeText(getApplicationContext(), "सफलतापूर्वक लॉग आउट किया गया", Toast.LENGTH_SHORT).show();

            // Launch QRCodeScannerActivity (login screen)
            Intent intent = new Intent(getApplicationContext(), org.tensorflow.lite.examples.facerecognition.tracking.QRCodeScannerActivity.class);
            startActivity(intent);
            finish();
        }, 3000);
    }


    private boolean checkAuthentication() {
        SharedPreferences prefs = getSharedPreferences("UserPrefs", MODE_PRIVATE);
        boolean isQrScanned = prefs.getBoolean("isQrScanned", false);
        boolean isLoggedIn = prefs.getBoolean("isLoggedIn", false);

        if (!isQrScanned || !isLoggedIn) {
            // Not authenticated, go to QR scanner
            Log.w(TAG, "User not authenticated. Redirecting to QR scanner.");
            Toast.makeText(this, "पहचान सत्यापन के लिए क्यू आर कोड स्कैन करें", Toast.LENGTH_LONG).show();
            speakText("लॉग इन के लिए क्यू आर स्कैन करें");
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                Intent intent = new Intent(this, org.tensorflow.lite.examples.facerecognition.tracking.QRCodeScannerActivity.class);
                startActivity(intent);
                finish();
            }, 2000);
            return false;
        }

        // User authenticated, now ensure camera is started
        if (!isCameraReady) {
            startCamera(); // Start the camera after authentication
        }

        email = prefs.getString("email", null);
        customerId = prefs.getString("customerId", null);

        if (email == null || customerId == null) {
            Log.e(TAG, "Authentication data incomplete");
            Toast.makeText(this, "सत्यापन की जानकारी अधूरी है। क्यू आर कोड दोबारा स्कैन करें।", Toast.LENGTH_LONG).show();
            speakText("सत्यापन में त्रुटि है। क्यू आर फिर स्कैन करें");
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                SharedPreferences.Editor editor = prefs.edit();
                editor.clear();
                editor.apply();
                Intent intent = new Intent(this, org.tensorflow.lite.examples.facerecognition.tracking.QRCodeScannerActivity.class);
                startActivity(intent);
                finish();
            }, 2000);
            return false;
        }

        Log.d(TAG, "Authenticated. Email: " + email);
        return true;
    }

    private void initializeComponents() {
        httpClient = new OkHttpClient.Builder()
                .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .build();
    }

    private void initializeTTS() {
        try {
            textToSpeech = new TextToSpeech(this, this);
            Log.d(TAG, "TTS initialization started...");
        } catch (Exception e) {
            Log.e(TAG, "Error initializing TTS", e);
            Toast.makeText(this, "आवाज़ शुरू होने में त्रुटि: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onInit(int status) {
        Log.d(TAG, "TTS onInit called with status: " + status);
        if (status == TextToSpeech.SUCCESS) {
            try {
                int result = trySetLanguage();
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    Log.e(TAG, "TTS Language not supported, trying default");
                    result = textToSpeech.setLanguage(Locale.getDefault());
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        Log.e(TAG, "No supported TTS language found");
                        Toast.makeText(this, "हिन्दी आवाज़ उपलब्ध नहीं है", Toast.LENGTH_LONG).show();
                        return;
                    }
                }
                isTTSReady = true;
                allowTTSAnnouncements = true;
                textToSpeech.setSpeechRate(1.2f);
                textToSpeech.setPitch(1.0f);
                Log.d(TAG, "TTS initialized successfully with language: " + textToSpeech.getLanguage());

                // Add this line to check if app is ready after TTS initialization
                checkAndAnnounceAppReady();

            } catch (Exception e) {
                Log.e(TAG, "Error configuring TTS", e);
                Toast.makeText(this, "आवाज़ की सेटिंग में त्रुटि: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        } else {
            String errorMsg = getTTSErrorMessage(status);
            Log.e(TAG, "TTS initialization failed: " + errorMsg);
            Toast.makeText(this, "Text-to-Speech initialization failed: " + errorMsg, Toast.LENGTH_LONG).show();
            mainHandler.postDelayed(this::retryTTSInitialization, 3000);
        }
    }

    private int trySetLanguage() {
        Locale[] locales = {new Locale("hi", "IN"), Locale.getDefault(), Locale.US};
        for (Locale locale : locales) {
            int result = textToSpeech.setLanguage(locale);
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                Log.d(TAG, "TTS language set to: " + locale.toString());
                return result;
            }
        }
        return TextToSpeech.LANG_NOT_SUPPORTED;
    }

    private String getTTSErrorMessage(int status) {
        switch (status) {
            case TextToSpeech.ERROR:
                return "Generic error";
            case TextToSpeech.ERROR_INVALID_REQUEST:
                return "Invalid request";
            case TextToSpeech.ERROR_NOT_INSTALLED_YET:
                return "TTS not installed yet";
            case TextToSpeech.ERROR_NETWORK:
                return "Network error";
            case TextToSpeech.ERROR_NETWORK_TIMEOUT:
                return "Network timeout";
            case TextToSpeech.ERROR_OUTPUT:
                return "Output error";
            case TextToSpeech.ERROR_SERVICE:
                return "Service error";
            case TextToSpeech.ERROR_SYNTHESIS:
                return "Synthesis error";
            default:
                return "Unknown error (code: " + status + ")";
        }
    }

    private void retryTTSInitialization() {
        Log.d(TAG, "Retrying TTS initialization...");
        if (textToSpeech != null) {
            textToSpeech.shutdown();
        }
        initializeTTS();
    }

    private void checkAndAnnounceAppReady() {
        Log.d(TAG, "Checking app ready status - TTS: " + allowTTSAnnouncements +
                ", Camera: " + isCameraReady + ", TTS Ready: " + isTTSReady +
                ", alreadyAnnounced: " + hasAnnouncedReady);
        // only once per “session”
        if (allowTTSAnnouncements && isCameraReady && isTTSReady && !hasAnnouncedReady) {
            speakText("ऐप तैयार है");
            hasAnnouncedReady = true;
            Log.d(TAG, "App ready announced");
        }
    }


    private void speakText(String text) {
        if (!allowTTSAnnouncements) {
            Log.d(TAG, "TTS announcements disabled, skipping: " + text);
            return;
        }
        if (!isTTSReady || textToSpeech == null) {
            Log.w(TAG, "TTS not ready, cannot speak: " + text);
            return;
        }
        if (text == null || text.trim().isEmpty()) {
            Log.w(TAG, "Empty text, nothing to speak");
            return;
        }
        if (text.equals(lastSpokenText)) {
            Log.d(TAG, "Same text as last spoken, skipping: " + text);
            return;
        }

        try {
            textToSpeech.stop();
            String cleanText = text.replaceAll("\\n", ". ").replaceAll(":", ",");
            if (cleanText.length() > 200) {
                cleanText = cleanText.substring(0, 197) + "...";
            }
            Bundle params = new Bundle();
            params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "TTS_ID_" + System.currentTimeMillis());

            String finalCleanText = cleanText;
            textToSpeech.setOnUtteranceCompletedListener(utteranceId -> {
                // This will be triggered when TTS has finished speaking
                Log.d(TAG, "TTS completed: " + finalCleanText);
                // Now, you can call finish or proceed with next steps.
                if (suppressExitTTS) {
                    return;
                }
            });

            int result = textToSpeech.speak(cleanText, TextToSpeech.QUEUE_FLUSH, params, null);
            if (result == TextToSpeech.SUCCESS) {
                lastSpokenText = text;
                Log.d(TAG, "Speaking: " + cleanText);
            } else {
                textToSpeech.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, null);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error speaking text: " + text, e);
        }
    }

    private void startCamera() {
        if (isLoggingOut) {
            Log.d(TAG, "Skipping camera initialization due to logout");
            return; // Skip camera initialization if logging out
        }

        ListenableFuture<ProcessCameraProvider> cameraProviderFuture = ProcessCameraProvider.getInstance(this);
        cameraProviderFuture.addListener(() -> {
            try {
                ProcessCameraProvider cameraProvider = cameraProviderFuture.get();
                this.cameraProvider = cameraProvider; // Store reference

                // Check if the camera provider is available
                if (cameraProvider != null) {

                    // Set up the camera selector (back/front camera)
                    CameraSelector cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA;

                    if (!cameraProvider.hasCamera(cameraSelector)) {
                        Log.e(TAG, "No back camera available");
                        // Try front camera as fallback
                        cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA;
                        if (!cameraProvider.hasCamera(cameraSelector)) {
                            Log.e(TAG, "No suitable camera found");
                            return;
                        }
                    }

                    // Set up preview and other use cases
                    Preview preview = new Preview.Builder().build();
                    preview.setSurfaceProvider(previewView.getSurfaceProvider());

                    ImageCapture imageCapture = new ImageCapture.Builder().build();
                    ImageAnalysis imageAnalysis = new ImageAnalysis.Builder()
                            .setTargetResolution(new Size(640, 480))
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build();

                    imageAnalysis.setAnalyzer(cameraExecutor, this);

                    // Bind to lifecycle
                    cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageCapture, imageAnalysis);
                    isCameraReady = true;
                    Log.d(TAG, "Camera bound successfully");

                    // Check if we can announce app ready
                    checkAndAnnounceAppReady();
                }
            } catch (ExecutionException | InterruptedException e) {
                Log.e(TAG, "Error binding camera", e);
            } catch (IllegalArgumentException e) {
                Log.e(TAG, "Lifecycle error during camera binding", e);
            } catch (CameraInfoUnavailableException e) {
                throw new RuntimeException(e);
            }
        }, ContextCompat.getMainExecutor(this));
    }



    // Also update your analyze method to be more defensive
    @OptIn(markerClass = ExperimentalGetImage.class)
    @Override
    public void analyze(@NonNull ImageProxy imageProxy) {

        if (!isProcessing) {
            processFrame(imageProxy);
        } else {
            imageProxy.close();
        }
    }

    private void processFrame(ImageProxy imageProxy) {
        isProcessing = true;
        Log.d(TAG, "Processing frame...");
        cameraExecutor.execute(() -> {
            try {
                Bitmap bitmap = imageProxyToBitmap(imageProxy);
                imageProxy.close();
                if (bitmap == null) {
                    Log.e(TAG, "Failed to convert ImageProxy to Bitmap");
                    mainHandler.post(() -> {
                        String errorMsg = "Image processing failed";
                        if (resultText != null) {
                            resultText.setText(errorMsg);
                        }
                        if (allowTTSAnnouncements) {
                            speakText(errorMsg);
                        }
                        isProcessing = false;
                    });
                    return;
                }
                sendFrameToBackend(bitmap);
            } catch (Exception e) {
                Log.e(TAG, "Error processing frame", e);
                mainHandler.post(() -> {
                    String errorMsg = "Processing error: " + e.getMessage();
                    if (resultText != null) {
                        resultText.setText(errorMsg);
                    }
                    if (allowTTSAnnouncements) {
                        speakText("विश्लेषण में त्रुटि हुई");
                    }
                    isProcessing = false;
                });
            }
        });
    }

    private Bitmap imageProxyToBitmap(ImageProxy imageProxy) {
        try {
            ImageProxy.PlaneProxy[] planes = imageProxy.getPlanes();
            ByteBuffer yBuffer = planes[0].getBuffer();
            ByteBuffer uBuffer = planes[1].getBuffer();
            ByteBuffer vBuffer = planes[2].getBuffer();
            int ySize = yBuffer.remaining();
            int uSize = uBuffer.remaining();
            int vSize = vBuffer.remaining();
            byte[] nv21 = new byte[ySize + uSize + vSize];
            yBuffer.get(nv21, 0, ySize);
            vBuffer.get(nv21, ySize, vSize);
            uBuffer.get(nv21, ySize + vSize, uSize);
            YuvImage yuvImage = new YuvImage(nv21, ImageFormat.NV21, imageProxy.getWidth(), imageProxy.getHeight(), null);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            yuvImage.compressToJpeg(new Rect(0, 0, imageProxy.getWidth(), imageProxy.getHeight()), 90, out);
            byte[] imageBytes = out.toByteArray();
            Bitmap bitmap = android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.length);
            int rotation = imageProxy.getImageInfo().getRotationDegrees();
            if (rotation != 0) {
                Matrix matrix = new Matrix();
                matrix.postRotate(rotation);
                bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
            }
            return bitmap;
        } catch (Exception e) {
            Log.e(TAG, "Error converting ImageProxy to Bitmap", e);
            return null;
        } finally {
            try {
                imageProxy.close();
            } catch (Exception e) {
                Log.e(TAG, "Error closing ImageProxy", e);
            }
        }
    }

    private void sendFrameToBackend(Bitmap frameBitmap) {
        try {
            Log.d(TAG, "Sending frame to backend for user: " + email);
            File file = new File(getCacheDir(), "frame_" + System.currentTimeMillis() + ".jpg");
            FileOutputStream outputStream = new FileOutputStream(file);
            frameBitmap.compress(Bitmap.CompressFormat.JPEG, 90, outputStream);
            outputStream.close();
            RequestBody requestBody = new MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("email", email)
                    .addFormDataPart("file", file.getName(), RequestBody.create(file, MediaType.parse("image/jpeg")))
                    .build();
            Request request = new Request.Builder()
                    .url(backendUrl)
                    .post(requestBody)
                    .addHeader("ngrok-skip-browser-warning", "true")
                    .build();
            httpClient.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(@NonNull Call call, @NonNull IOException e) {
                    Log.e(TAG, "Network request failed", e);
                    mainHandler.post(() -> {
                        String errorMsg = "Network error: " + e.getMessage();
                        if (resultText != null) {
                            resultText.setText(errorMsg);
                        }
                        if (allowTTSAnnouncements) {
                            speakText("नेटवर्क से संपर्क नहीं हो पा रहा");
                        }
                        // Optionally provide a retry mechanismF
                    });
                }


                @Override
                public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                    ResponseBody responseBody = response.body();
                    Log.d(TAG, "Response code: " + response.code());
                    if (response.isSuccessful() && responseBody != null) {
                        String responseString = responseBody.string();
                        Log.d(TAG, "Backend response: " + responseString);
                        String displayText = parseResponse(responseString);
                        if (!displayText.isEmpty()) {
                            String speechText = createSpeechText(responseString);
                            if (allowTTSAnnouncements) {
                                speakText(speechText);
                            }
                        }
                        mainHandler.post(() -> {
                            if (resultText != null) {
                                resultText.setText(" " + "\n" + (displayText.isEmpty() ? "कोई पहचाना गया चेहरा नहीं मिला" : displayText));
                            }
                            scheduleNextProcessing();
                        });
                    } else {
                        String errorBody = responseBody != null ? responseBody.string() : "No response body";
                        Log.e(TAG, "Backend response failed: " + response.code() + " - " + errorBody);
                        mainHandler.post(() -> {
                            String errorMsg = "Recognition failed: HTTP " + response.code();
                            if (resultText != null) {
                                resultText.setText("उपयोगकर्ता: " + email.split("@")[0] + "\n" + errorMsg);
                            }
                            if (allowTTSAnnouncements) {
                                speakText("चेहरे की पहचान नहीं हो सकी");
                            }
                            scheduleNextProcessing();
                        });
                    }
                    file.delete();
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Error sending frame to backend", e);
            mainHandler.post(() -> {
                String errorMsg = "Backend error: " + e.getMessage();
                if (resultText != null) {
                    resultText.setText("उपयोगकर्ता: " + email.split("@")[0] + "\n" + errorMsg);
                }
                if (allowTTSAnnouncements) {
                    speakText("सर्वर से संपर्क नहीं हो सका");
                }
                scheduleNextProcessing();
            });
        }
    }

    private void scheduleNextProcessing() {
        mainHandler.postDelayed(() -> {
            isProcessing = false;
            Log.d(TAG, "Ready for next processing");
        }, 2000);
    }

    private String parseResponse(String responseBody) {
        try {
            JSONObject json = new JSONObject(responseBody);
            JSONArray faces = json.getJSONArray("faces");
            List<String> recognizedFaces = new ArrayList<>();
            for (int i = 0; i < faces.length(); i++) {
                JSONObject face = faces.getJSONObject(i);
                String name = face.getString("name");
                if (!name.equals("Unknown")) {
                    String position = face.getString("position");
                    recognizedFaces.add(name + " on your " + position);
                }
            }
            if (!recognizedFaces.isEmpty()) {
                return String.join("\n", recognizedFaces);
            }
            return "";
        } catch (Exception e) {
            Log.e(TAG, "Error parsing response", e);
            return "";
        }
    }

    private String createSpeechText(String responseBody) {
        try {
            JSONObject json = new JSONObject(responseBody);
            JSONArray faces = json.getJSONArray("faces");
            List<String> recognizedFaces = new ArrayList<>();
            for (int i = 0; i < faces.length(); i++) {
                JSONObject face = faces.getJSONObject(i);
                String name = face.getString("name");
                if (!name.equals("Unknown")) {
                    String position = face.getString("position");
                    // Speak a Hindi sentence while preserving the recognized person's name.
                    String side;
                    if ("left".equalsIgnoreCase(position)) {
                        side = "बाईं ओर";
                    } else if ("right".equalsIgnoreCase(position)) {
                        side = "दाईं ओर";
                    } else if ("center".equalsIgnoreCase(position) || "middle".equalsIgnoreCase(position)) {
                        side = "सामने";
                    } else {
                        side = "आसपास";
                    }
                    recognizedFaces.add(name + " आपके " + side + " दिखाई दे रहे हैं");
                }
            }
            if (!recognizedFaces.isEmpty()) {
                return String.join(". ", recognizedFaces);
            }
            return "";
        } catch (Exception e) {
            Log.e(TAG, "Error creating speech text", e);
            return "";
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            if (allPermissionsGranted()) {
                // Add delay to ensure activity is ready
                mainHandler.postDelayed(() -> {
                    if (isActivitySafe()) {
                        startCamera(); // Ensure camera is started if permissions are granted
                    }
                }, 100);
            } else {
                Toast.makeText(this, "ज़रूरी अनुमतियाँ नहीं दी गईं", Toast.LENGTH_SHORT).show();
                finish();
            }
        }
    }


    @Override
    public synchronized void onBackPressed() {
        if (currentLogoutDialog != null && currentLogoutDialog.isShowing()) {
            currentLogoutDialog.dismiss();
            speakText("लॉग आउट रद्द किया गया");
            currentLogoutDialog = null;
            return;
        }
        super.onBackPressed();
        if (!suppressExitTTS) {
            speakText("सेवा में वापस जा रहे हैं");
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        autoReturnHandler.removeCallbacks(autoReturnRunnable);
        Log.d(TAG, "onDestroy called");

        // Set flag to prevent any further camera operations
        isLoggingOut = true;

        // Cleanup dialog
        if (currentLogoutDialog != null && currentLogoutDialog.isShowing()) {
            currentLogoutDialog.dismiss();
            currentLogoutDialog = null;
        }

        // Release media players immediately
        if (mediaPlayerMicOn != null) {
            mediaPlayerMicOn.release();
            mediaPlayerMicOn = null;
        }
        if (mediaPlayerMicOff != null) {
            mediaPlayerMicOff.release();
            mediaPlayerMicOff = null;
        }



        // Delay TTS shutdown to allow speech to complete
        if (textToSpeech != null) {
            new Handler().postDelayed(() -> {
                if (textToSpeech != null) {
                    textToSpeech.shutdown();
                }
            }, 2000);
        }

        // Shutdown camera executor
        if (cameraExecutor != null && !cameraExecutor.isShutdown()) {
            cameraExecutor.shutdown();
            try {
                if (!cameraExecutor.awaitTermination(1000, TimeUnit.MILLISECONDS)) {
                    cameraExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                cameraExecutor.shutdownNow();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        Log.d(TAG, "onPause called");
        if (!isLoggingOut) {

        }
    }



    private boolean isActivitySafe() {
        return !isFinishing() && !isDestroyed() && !isChangingConfigurations();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }


    @Override
    protected void onResume() {
        super.onResume();

        IntentFilter filter = new IntentFilter(Intent.ACTION_SHUTDOWN);
        registerReceiver(shutdownReceiver, filter);

        // Ensure the camera is initialized if not already
        if (checkAuthentication()) {
            if (!isCameraReady) {
                previewView.setVisibility(View.VISIBLE);
                startCamera();  // Start the camera if it's not ready
                // Announce app is ready after a small delay
            }
        }
    }




    class BoundingBoxOverlay extends android.view.View {
        private Paint paint;

        public BoundingBoxOverlay(Context context) {
            super(context);
            init();
        }

        public BoundingBoxOverlay(Context context, android.util.AttributeSet attrs) {
            super(context, attrs);
            init();
        }

        public BoundingBoxOverlay(Context context, android.util.AttributeSet attrs, int defStyleAttr) {
            super(context, attrs, defStyleAttr);
            init();
        }

        private void init() {
            paint = new Paint();
            paint.setColor(Color.RED);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(6f);
            paint.setAntiAlias(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
        }
    }
}
