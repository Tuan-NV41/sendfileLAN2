package com.example.lanshare2

import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import okhttp3.*
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private var baseUrl: String? = null
    private var sessionToken: String? = null
    private var okHttp: OkHttpClient? = null

    private val pickFiles = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (!uris.isNullOrEmpty()) uploadFiles(uris) }

    private val pickFolder = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> uri?.let { uploadFolder(it) } }

    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        if (result != null && result.contents != null) {
            handleQr(result.contents!!)
        } else {
            toast("Huỷ quét QR")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 64, 32, 64)
        }
        val btnScan = Button(this).apply { text = "Quét QR để ghép cặp" }
        val btnPickFiles = Button(this).apply { text = "Chọn FILE để gửi" }
        val btnPickFolder = Button(this).apply { text = "Chọn FOLDER để gửi" }
        root.addView(btnScan)
        root.addView(btnPickFiles)
        root.addView(btnPickFolder)
        setContentView(root)

        btnScan.setOnClickListener {
            val options = ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            options.setPrompt("Đưa QR vào khung")
            options.setBeepEnabled(false)
            scanLauncher.launch(options)
        }
        btnPickFiles.setOnClickListener {
            if (sessionToken == null) { toast("Hãy ghép cặp trước"); return@setOnClickListener }
            pickFiles.launch(arrayOf("*/*"))
        }
        btnPickFolder.setOnClickListener {
            if (sessionToken == null) { toast("Hãy ghép cặp trước"); return@setOnClickListener }
            pickFolder.launch(null)
        }
    }

    private fun handleQr(qrText: String) {
        try {
            val obj = JSONObject(qrText)
            val url = obj.getString("url")
            val token = obj.getString("token")
            val certPemB64 = obj.getString("certPemB64")
            val pairPath = obj.optString("pairPath", "/pair")

            okHttp = buildClientWithCert(certPemB64)
            baseUrl = url

            val req = Request.Builder()
                .url("$url$pairPath?token=$token")
                .post(RequestBody.create(null, ByteArray(0)))
                .build()
            okHttp!!.newCall(req).enqueue(object : Callback {
                override fun onFailure(call: Call, e: java.io.IOException) {
                    runOnUiThread { toast("Pair lỗi: ${e.message}") }
                }
                override fun onResponse(call: Call, resp: Response) {
                    if (!resp.isSuccessful) {
                        runOnUiThread { toast("Pair HTTP ${resp.code}") }
                        return
                    }
                    sessionToken = resp.header("X-Session-Token")
                    runOnUiThread { toast("Đã ghép cặp!") }
                }
            })
        } catch (e: Exception) {
            toast("QR không hợp lệ: ${e.message}")
        }
    }

    private fun buildClientWithCert(certPemB64: String): OkHttpClient {
        val pemBytes = Base64.decode(certPemB64, Base64.DEFAULT)
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(pemBytes)) as X509Certificate

        val ks = KeyStore.getInstance(KeyStore.getDefaultType())
        ks.load(null, null)
        ks.setCertificateEntry("pc", cert)

        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(ks)
        val trustManager = tmf.trustManagers[0] as X509TrustManager

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf(trustManager), SecureRandom())

        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .retryOnConnectionFailure(true)
            .build()
    }

    private fun uploadFiles(uris: List<Uri>) {
        val client = okHttp ?: run { toast("Chưa ghép cặp"); return }
        val url = "${baseUrl}/upload"
        val executor = Executors.newFixedThreadPool(autoThreads(uris))
        uris.forEach { uri ->
            executor.execute {
                val name = getName(uri)
                val size = getSize(uri)
                val sha256 = sha256(uri)
                val body = object : RequestBody() {
                    override fun contentType() = "application/octet-stream".toMediaTypeOrNull()
                    override fun contentLength() = size
                    override fun writeTo(sink: okhttp3.internal.http2.Http2Stream?) { }
                    override fun writeTo(sink: okio.BufferedSink) {
                        contentResolver.openInputStream(uri)!!.source().use { src ->
                            sink.writeAll(src)
                        }
                    }
                }
                val req = Request.Builder()
                    .url("$url?name=${name}&size=${size}&sha256=${sha256}")
                    .addHeader("Authorization", "Bearer $sessionToken")
                    .put(body)
                    .build()
                try {
                    client.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code}")
                    }
                } catch (e: Exception) {
                    runOnUiThread { toast("Gửi $name lỗi: ${e.message}") }
                }
            }
        }
    }

    private fun uploadFolder(treeUri: Uri) {
        val doc = DocumentFile.fromTreeUri(this, treeUri) ?: return
        val files = doc.listFiles().filter { it.isFile }
        uploadFiles(files.map { it.uri })
    }

    private fun sha256(uri: Uri): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        contentResolver.openInputStream(uri)!!.use { ins ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun getName(uri: Uri): String =
        DocumentFile.fromSingleUri(this, uri)?.name ?: "file.bin"

    private fun getSize(uri: Uri): Long =
        contentResolver.openAssetFileDescriptor(uri, "r")?.length ?: -1

    private fun autoThreads(uris: List<Uri>): Int {
        val total = uris.sumOf { getSize(it).coerceAtLeast(0) }
        return when {
            total >= 512L * 1024 * 1024 -> 8
            total >= 128L * 1024 * 1024 -> 4
            total >= 32L * 1024 * 1024  -> 2
            else -> 1
        }
    }

    private fun toast(s: String) = runOnUiThread {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    }
}