package cl.inacap.ventanaiot

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

class MainActivity : AppCompatActivity() {

    companion object {
        private const val AWS_API_URL = "https://dnd1uramzf.execute-api.us-east-1.amazonaws.com/prod"
        private const val AWS_API_KEY = "InacapIoT2026Segura!"
        private const val PREFS_NAME = "VentanaIoTSecureCache"
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var sesionActiva = false
    private var modoActual = "AUTO"
    private var ordenActual = "CERRAR"

    private lateinit var layoutAuth: LinearLayout
    private lateinit var layoutDashboard: LinearLayout
    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var tvAuthStatus: TextView
    private lateinit var tvUsuarioActivo: TextView
    private lateinit var tvConexionStatus: TextView
    private lateinit var tvTemperatura: TextView
    private lateinit var tvHumedad: TextView
    private lateinit var tvUltimaLectura: TextView
    private lateinit var tvEstadoVentana: TextView
    private lateinit var tvLimitSwitches: TextView
    private lateinit var tvModoActual: TextView
    private lateinit var etUmbralTemp: EditText
    private lateinit var etUmbralHum: EditText
    private lateinit var tvHistorial: TextView

    private val googleSignInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            val email = account?.email ?: "Usuario Google"
            val displayName = account?.displayName ?: email

            tvUsuarioActivo.text = "Google: $displayName"
            tvAuthStatus.text = ""
            layoutAuth.visibility = View.GONE
            layoutDashboard.visibility = View.VISIBLE
            sesionActiva = true
            mainHandler.post(cicloSincronizacion)
        } catch (e: ApiException) {
            tvAuthStatus.text = "Error Google Auth (Código ${e.statusCode}): ${e.message}"
        } catch (e: Exception) {
            tvAuthStatus.text = "Error al autenticar con Google: ${e.message}"
        }
    }

    private val cicloSincronizacion = object : Runnable {
        override fun run() {
            if (sesionActiva) {
                sincronizarConAWS()
                mainHandler.postDelayed(this, 3000)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        vincularVistas()
        configurarEventos()
        cargarCacheLocal()
    }

    private fun vincularVistas() {
        layoutAuth = findViewById(R.id.layoutAuth)
        layoutDashboard = findViewById(R.id.layoutDashboard)
        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        tvAuthStatus = findViewById(R.id.tvAuthStatus)
        tvUsuarioActivo = findViewById(R.id.tvUsuarioActivo)
        tvConexionStatus = findViewById(R.id.tvConexionStatus)
        tvTemperatura = findViewById(R.id.tvTemperatura)
        tvHumedad = findViewById(R.id.tvHumedad)
        tvUltimaLectura = findViewById(R.id.tvUltimaLectura)
        tvEstadoVentana = findViewById(R.id.tvEstadoVentana)
        tvLimitSwitches = findViewById(R.id.tvLimitSwitches)
        tvModoActual = findViewById(R.id.tvModoActual)
        etUmbralTemp = findViewById(R.id.etUmbralTemp)
        etUmbralHum = findViewById(R.id.etUmbralHum)
        tvHistorial = findViewById(R.id.tvHistorial)
    }

    private fun configurarEventos() {
        findViewById<View>(R.id.btnLogin).setOnClickListener {
            autenticarUsuario()
        }

        findViewById<View>(R.id.btnGoogleSignIn).setOnClickListener {
            iniciarSesionGoogle()
        }

        findViewById<Button>(R.id.btnCerrarSesion).setOnClickListener {
            sesionActiva = false
            mainHandler.removeCallbacks(cicloSincronizacion)
            layoutDashboard.visibility = View.GONE
            layoutAuth.visibility = View.VISIBLE
            etPassword.text.clear()
        }

        findViewById<Button>(R.id.btnModoAuto).setOnClickListener {
            enviarControlVentana("AUTO", ordenActual)
        }

        findViewById<Button>(R.id.btnModoManual).setOnClickListener {
            enviarControlVentana("MANUAL", ordenActual)
        }

        findViewById<Button>(R.id.btnAbrirVentana).setOnClickListener {
            enviarControlVentana("MANUAL", "ABRIR")
        }

        findViewById<Button>(R.id.btnCerrarVentana).setOnClickListener {
            enviarControlVentana("MANUAL", "CERRAR")
        }

        findViewById<Button>(R.id.btnGuardarUmbrales).setOnClickListener {
            enviarControlVentana(modoActual, ordenActual)
        }
    }

    private fun hayInternet(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun autenticarUsuario() {
        val user = etUsername.text.toString().trim()
        val pass = etPassword.text.toString().trim()

        if (user.isEmpty() || pass.isEmpty()) {
            tvAuthStatus.text = "Ingresa usuario y contraseña."
            return
        }

        if (!hayInternet()) {
            tvAuthStatus.text = "Sin conexión a Internet para validar credenciales."
            return
        }

        tvAuthStatus.text = "Verificando credenciales seguras..."

        executor.execute {
            val payload = JSONObject().apply {
                put("username", user)
                put("password", pass)
                put("rol", "OPERADOR")
            }

            val (code, response) = ejecutarPeticionHTTPS("POST", "/auth/login", payload.toString())

            mainHandler.post {
                if (code == 200) {
                    val json = JSONObject(response)
                    val rol = json.optString("rol", "OPERADOR")
                    tvUsuarioActivo.text = "Operador: $user ($rol)"
                    tvAuthStatus.text = ""
                    layoutAuth.visibility = View.GONE
                    layoutDashboard.visibility = View.VISIBLE
                    sesionActiva = true
                    mainHandler.post(cicloSincronizacion)
                } else {
                    tvAuthStatus.text = "Acceso denegado (HTTP $code). Verifica tus datos."
                }
            }
        }
    }

    private fun iniciarSesionGoogle() {
        if (!hayInternet()) {
            tvAuthStatus.text = "Sin conexión a Internet."
            return
        }

        tvAuthStatus.text = "Verificando identidad con Google..."

        val webClientId = try {
            getString(R.string.default_web_client_id)
        } catch (_: Exception) {
            "718372890714-tia1gljssoeh6ra3bnb0j32ba9era1qp.apps.googleusercontent.com"
        }

        val credentialManager = CredentialManager.create(this)
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(false)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        lifecycleScope.launch {
            try {
                val result = credentialManager.getCredential(this@MainActivity, request)
                val credential = result.credential
                if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    val email = googleIdTokenCredential.id
                    val displayName = googleIdTokenCredential.displayName ?: email

                    tvUsuarioActivo.text = "Google: $displayName"
                    tvAuthStatus.text = ""
                    layoutAuth.visibility = View.GONE
                    layoutDashboard.visibility = View.VISIBLE
                    sesionActiva = true
                    mainHandler.post(cicloSincronizacion)
                } else {
                    iniciarSesionGoogleLegacy(webClientId)
                }
            } catch (_: Exception) {
                // Si la API moderna falla por Play Services antiguo/sin actualizar, usar fallback Play Services Auth
                iniciarSesionGoogleLegacy(webClientId)
            }
        }
    }

    private fun iniciarSesionGoogleLegacy(webClientId: String) {
        try {
            val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(webClientId)
                .requestEmail()
                .build()
            val googleSignInClient = GoogleSignIn.getClient(this, gso)
            googleSignInLauncher.launch(googleSignInClient.signInIntent)
        } catch (e: Exception) {
            tvAuthStatus.text = "Error al iniciar verificación de Google: ${e.message}"
        }
    }

    private fun enviarControlVentana(nuevoModo: String, nuevaOrden: String) {
        val uTemp = etUmbralTemp.text.toString().toDoubleOrNull() ?: 26.0
        val uHum = etUmbralHum.text.toString().toDoubleOrNull() ?: 70.0

        val payload = JSONObject().apply {
            put("modo", nuevoModo)
            put("orden_servo", nuevaOrden)
            put("umbral_temp", uTemp)
            put("umbral_hum", uHum)
        }

        if (!hayInternet()) {
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString("comando_pendiente", payload.toString())
                .apply()
            Toast.makeText(this, "Sin red: orden guardada en caché local", Toast.LENGTH_SHORT).show()
            return
        }

        executor.execute {
            val (code, _) = ejecutarPeticionHTTPS("POST", "/ventana/control", payload.toString())
            mainHandler.post {
                if (code == 200) {
                    Toast.makeText(this, "Orden enviada: $nuevoModo / $nuevaOrden", Toast.LENGTH_SHORT).show()
                    sincronizarConAWS()
                } else {
                    Toast.makeText(this, "Error al enviar orden (HTTP $code)", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun sincronizarConAWS() {
        if (!hayInternet()) {
            tvConexionStatus.text = "AWS Cloud: OFFLINE (Mostrando caché local)"
            return
        }

        executor.execute {
            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val pendiente = prefs.getString("comando_pendiente", null)
            if (pendiente != null) {
                val (syncCode, _) = ejecutarPeticionHTTPS("POST", "/ventana/control", pendiente)
                if (syncCode == 200) {
                    prefs.edit().remove("comando_pendiente").apply()
                }
            }

            val (codeEstado, respEstado) = ejecutarPeticionHTTPS("GET", "/ventana/estado", null)
            val (codeTel, respTel) = ejecutarPeticionHTTPS("GET", "/telemetria", null)

            mainHandler.post {
                if (codeEstado == 200) {
                    tvConexionStatus.text = "● Nube AWS: Conectado"
                    val est = JSONObject(respEstado)
                    modoActual = est.optString("modo", "AUTO")
                    ordenActual = est.optString("orden_servo", "CERRAR")
                    val estadoVentana = est.optString("estado_ventana", "CERRADA")
                    val ls1 = if (est.optBoolean("limit_switch_1_abierto", false)) "SÍ" else "NO"
                    val ls2 = if (est.optBoolean("limit_switch_2_cerrado", true)) "SÍ" else "NO"

                    tvEstadoVentana.text = "Estado de Ventana: $estadoVentana"
                    tvLimitSwitches.text = "Fin Carrera Apertura (LS1): $ls1\nFin Carrera Cierre (LS2): $ls2"
                    tvModoActual.text = "Modo: $modoActual (Orden: $ordenActual)"

                    prefs.edit().putString("cache_estado", respEstado).apply()
                }

                if (codeTel == 200) {
                    val telJson = JSONObject(respTel)
                    val lecturas = telJson.optJSONArray("lecturas")
                    if (lecturas != null && lecturas.length() > 0) {
                        val ultima = lecturas.getJSONObject(0)
                        val temp = ultima.optDouble("temperatura", 0.0)
                        val hum = ultima.optDouble("humedad", 0.0)
                        val ts = ultima.optString("timestamp", "")

                        tvTemperatura.text = "$temp °C"
                        tvHumedad.text = "$hum %"
                        tvUltimaLectura.text = "Último registro: $ts"

                        val sb = StringBuilder()
                        val maxItems = minOf(lecturas.length(), 5)
                        for (i in 0 until maxItems) {
                            val item = lecturas.getJSONObject(i)
                            sb.append("• ${item.optDouble("temperatura")}°C | ${item.optDouble("humedad")}% (${item.optString("origen_sync")})\n")
                        }
                        tvHistorial.text = sb.toString().trim()
                        prefs.edit().putString("cache_telemetria", respTel).apply()
                    }
                }
            }
        }
    }

    private fun cargarCacheLocal() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString("cache_estado", null)?.let {
            val est = JSONObject(it)
            tvEstadoVentana.text = "Estado de Ventana (Caché): ${est.optString("estado_ventana", "CERRADA")}"
        }
    }

    private fun ejecutarPeticionHTTPS(metodo: String, ruta: String, jsonBody: String?): Pair<Int, String> {
        return try {
            val url = URL(AWS_API_URL + ruta)
            val conn = url.openConnection() as HttpsURLConnection
            conn.requestMethod = metodo
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("x-api-key", AWS_API_KEY)
            conn.setRequestProperty("Content-Type", "application/json")

            if (jsonBody != null) {
                conn.doOutput = true
                OutputStreamWriter(conn.outputStream).use { it.write(jsonBody) }
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            Pair(code, body)
        } catch (e: Exception) {
            Pair(-1, e.message ?: "Error de red")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(cicloSincronizacion)
        executor.shutdown()
    }
}
