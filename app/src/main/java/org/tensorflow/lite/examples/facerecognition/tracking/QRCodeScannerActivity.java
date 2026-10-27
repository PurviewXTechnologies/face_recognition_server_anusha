package org.tensorflow.lite.examples.facerecognition.tracking;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.RemoteException;
import android.speech.tts.TextToSpeech;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import android.Manifest;
import androidx.appcompat.app.AppCompatActivity;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import org.tensorflow.lite.examples.facerecognition.MainActivity;
import org.tensorflow.lite.examples.facerecognition.R;
import com.vuzix.sdk.speechrecognitionservice.VuzixSpeechClient;

import java.util.Locale;
import java.util.regex.Pattern;

public class QRCodeScannerActivity extends AppCompatActivity implements TextToSpeech.OnInitListener {

    private static final String TAG = "QRCodeScannerActivity";
    private static final int CAMERA_REQUEST_CODE = 101;
    private static final String PREFS_NAME = "UserPrefs";

    // UI
    private Button scanQrButton;
    private TextView loginPrompt;
    private ProgressBar scanningProgressBar;
    private TextView statusMessage;

    // TTS
    private TextToSpeech textToSpeech;
    private boolean isTTSReady = false;
    private boolean shouldSpeakPrompt = false;

    // Vuzix Speech Client for Wake Words and Voice Commands
    private VuzixSpeechClient vuzixSpeechClient;

    // Email regex
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$"
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_qrcode_scanner);

        // Initialize your UI references
        initializeViews();

        // Initialize VuzixSpeechClient for Wake Words and Voice Commands
        try {
            vuzixSpeechClient = new VuzixSpeechClient(this);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
        vuzixSpeechClient.insertWakeWordPhrase("hello seva");
        vuzixSpeechClient.insertKeycodePhrase("Go Back", KeyEvent.KEYCODE_E);
        vuzixSpeechClient.insertKeycodePhrase("Go Home", KeyEvent.KEYCODE_H);
        vuzixSpeechClient.insertKeycodePhrase("Where am I", KeyEvent.KEYCODE_W);
        vuzixSpeechClient.insertKeycodePhrase("Scan", KeyEvent.KEYCODE_S);

        // Initialize Text to Speech (TTS)
        textToSpeech = new TextToSpeech(this, this);

        // Check existing authentication
        checkExistingAuthentication();
    }

    private void initializeViews() {
        scanQrButton = findViewById(R.id.scan_qr_button);
        loginPrompt = findViewById(R.id.login_prompt);
        scanningProgressBar = findViewById(R.id.scanningProgressBar);
        statusMessage = findViewById(R.id.status_message);

        scanQrButton.setOnClickListener(v -> initiateQRScanner());
        scanningProgressBar.setVisibility(View.GONE);
    }

    private boolean checkExistingAuthentication() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        boolean scanned = prefs.getBoolean("isQrScanned", false);
        boolean logged = prefs.getBoolean("isLoggedIn", false);

        if (scanned && logged) {
            String email = prefs.getString("email", null);
            String customerId = prefs.getString("customerId", null);
            if (email != null && customerId != null && isValidEmail(email)) {
                showLoadingState("Authenticating user: " + email.split("@")[0]);
                new Handler().postDelayed(this::navigateToMainActivity, 1000);
                return true; // User is authenticated
            } else {
                clearUserSession();
            }
        }
        showScannerInterface();
        return false; // User needs to scan QR
    }

    private void showScannerInterface() {
        scanQrButton.setVisibility(View.VISIBLE);
        loginPrompt.setVisibility(View.VISIBLE);
        scanningProgressBar.setVisibility(View.GONE);
        statusMessage.setVisibility(View.GONE);

        // Set flag to speak prompt when TTS is ready
        shouldSpeakPrompt = true;

        // If TTS is already ready, speak immediately
        if (isTTSReady) {
            speakText("लॉग इन के लिए क्यू आर कोड स्कैन करें");
            shouldSpeakPrompt = false;
        }
    }

    private void showLoadingState(String msg) {
        scanQrButton.setVisibility(View.GONE);
        loginPrompt.setVisibility(View.GONE);
        scanningProgressBar.setVisibility(View.VISIBLE);
        statusMessage.setText(msg);
        statusMessage.setVisibility(View.VISIBLE);

        // Clear the flag since we're not showing scanner interface
        shouldSpeakPrompt = false;
    }

    private void initiateQRScanner() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startQRScanner();
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST_CODE);
        }
    }

    private void startQRScanner() {
        IntentIntegrator integrator = new IntentIntegrator(this);
        integrator.setOrientationLocked(false);
        integrator.setPrompt("लॉग इन के लिए क्यू आर कोड स्कैन करें\nकोड को फ़्रेम में रखें");
        integrator.setBeepEnabled(true);
        integrator.setCaptureActivity(com.journeyapps.barcodescanner.CaptureActivity.class);
        integrator.initiateScan();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        IntentResult result = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (result != null) {
            if (result.getContents() == null) {
                Toast.makeText(this, "स्कैन रद्द कर दिया गया", Toast.LENGTH_SHORT).show();
                showScannerInterface();
            } else {
                validateQrCode(result.getContents());
            }
        } else {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    private void validateQrCode(String qrData) {
        showLoadingState("Validating QR code...");
        QRData parsed = QRData.parse(qrData);
        if (parsed != null && parsed.isValid()) {
            showLoadingState("सत्यापन सफल हुआ!");
            speakText("लॉग इन सफल हुआ");
            saveUserSession(parsed.email, parsed.customerId);
            new Handler().postDelayed(this::navigateToMainActivity, 1500);
        } else {
            Toast.makeText(this, "अमान्य क्यू आर कोड", Toast.LENGTH_LONG).show();
            showScannerInterface();
        }
    }

    private void saveUserSession(String email, String customerId) {
        SharedPreferences.Editor editor = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit();
        editor.putString("email", email);
        editor.putString("customerId", customerId);
        editor.putBoolean("isLoggedIn", true);
        editor.putBoolean("isQrScanned", true);
        editor.apply();
    }

    private void clearUserSession() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().clear().apply();
    }

    private boolean isValidEmail(String email) {
        return EMAIL_PATTERN.matcher(email).matches();
    }

    private void navigateToMainActivity() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        intent.putExtra("fresh_login", true);
        startActivity(intent);
        finish();
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            int res = textToSpeech.setLanguage(Locale.getDefault());
            if (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED) {
                isTTSReady = true;
                scanQrButton.setEnabled(true);

                if (shouldSpeakPrompt) {
                    speakText("लॉग इन के लिए क्यू आर कोड स्कैन करें");
                    shouldSpeakPrompt = false;
                }
            }
        }
    }

    private void speakText(String text) {
        if (textToSpeech != null && isTTSReady) {
            textToSpeech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "QR_TTS");
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (textToSpeech != null) {
            textToSpeech.stop();
            textToSpeech.shutdown();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkExistingAuthentication();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == CAMERA_REQUEST_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startQRScanner();
            } else {
                Toast.makeText(this, "क्यू आर स्कैन करने के लिए कैमरे की अनुमति दें", Toast.LENGTH_LONG).show();
            }
        }
    }

    // Handle Wake Words and Voice Commands



    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_E:
                Log.d(TAG, "Go Back command triggered");
                speakText("back to seva.");
                // Close the app completely
                finishAffinity(); // This will close the app and remove all activities from the stack
                return true;
            case KeyEvent.KEYCODE_H:
                Log.d(TAG, "Go Home command triggered");
                speakText("back to seva.");
                // Close the app completely
                finishAffinity(); // This will close the app and remove all activities from the stack
                return true;
            case KeyEvent.KEYCODE_W:
                Log.d(TAG, "Where am I command triggered");
                speakText("You are in the QR Code scanner.");
                return true;
            case KeyEvent.KEYCODE_S: // Handle the "Scan" command
                Log.d(TAG, "Scan command triggered");
                scanQrButton.performClick();  // Simulate button click to start QR scanning
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    public void onBackPressed() {
        // Exit the app when back is pressed
        super.onBackPressed();
        finishAffinity(); // Close the app and remove all activities from the stack
    }

    // QRData helper for parsing QR contents
    private static class QRData {
        final String email, customerId;
        QRData(String e, String id) { email = e; customerId = id; }

        static QRData parse(String raw) {
            if (raw == null) return null;
            String[] parts = raw.split(",");
            String e = null, id = null;
            for (String p : parts) {
                p = p.trim();
                if (p.startsWith("Email:")) e = p.substring(6);
                if (p.startsWith("ID:")) id = p.substring(3);
            }
            if (e != null && id != null) return new QRData(e, id);
            return null;
        }

        boolean isValid() {
            return email != null && !email.isEmpty() && customerId != null && !customerId.isEmpty();
        }
    }
}
