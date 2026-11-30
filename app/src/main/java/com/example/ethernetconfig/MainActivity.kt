package com.example.ethernetconfig

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import rikka.shizuku.Shizuku
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQUEST_CODE_SHIZUKU = 1001
    }

    private lateinit var tvModeBadge: TextView
    private lateinit var tvShizukuStatus: TextView
    private lateinit var btnShizukuAuth: Button
    private lateinit var tvStatus: TextView
    private lateinit var etInterface: EditText
    private lateinit var btnRefresh: Button
    private lateinit var btnFillCurrent: Button
    private lateinit var rgMode: RadioGroup
    private lateinit var rbDhcp: RadioButton
    private lateinit var rbStatic: RadioButton
    private lateinit var tvDhcpHint: TextView
    private lateinit var layoutStaticFields: LinearLayout
    private lateinit var etIp: EditText
    private lateinit var etMask: EditText
    private lateinit var etGateway: EditText
    private lateinit var etDns: EditText
    private lateinit var btnApply: Button
    private lateinit var tvLog: TextView

    private var latestInfo: EthernetConfigHelper.InterfaceInfo? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { updateShizukuUi() }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { updateShizukuUi() }
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE_SHIZUKU) {
                runOnUiThread {
                    updateShizukuUi()
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        tvLog.text = "✅ Shizuku 免 Root 授权成功，可直接切换 DHCP 或静态 IP"
                    } else {
                        tvLog.text = "❌ Shizuku 授权被拒绝"
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvModeBadge = findViewById(R.id.tvModeBadge)
        tvShizukuStatus = findViewById(R.id.tvShizukuStatus)
        btnShizukuAuth = findViewById(R.id.btnShizukuAuth)
        tvStatus = findViewById(R.id.tvStatus)
        etInterface = findViewById(R.id.etInterface)
        btnRefresh = findViewById(R.id.btnRefresh)
        btnFillCurrent = findViewById(R.id.btnFillCurrent)
        rgMode = findViewById(R.id.rgMode)
        rbDhcp = findViewById(R.id.rbDhcp)
        rbStatic = findViewById(R.id.rbStatic)
        tvDhcpHint = findViewById(R.id.tvDhcpHint)
        layoutStaticFields = findViewById(R.id.layoutStaticFields)
        etIp = findViewById(R.id.etIp)
        etMask = findViewById(R.id.etMask)
        etGateway = findViewById(R.id.etGateway)
        etDns = findViewById(R.id.etDns)
        btnApply = findViewById(R.id.btnApply)
        tvLog = findViewById(R.id.tvLog)

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)

        loadSavedPrefs()
        updateModeUi(rbStatic.isChecked)
        updateShizukuUi()

        btnShizukuAuth.setOnClickListener { handleShizukuAction() }

        rgMode.setOnCheckedChangeListener { _, checkedId ->
            updateModeUi(checkedId == R.id.rbStatic)
        }

        btnRefresh.setOnClickListener {
            updateShizukuUi()
            refreshStatus()
        }
        btnFillCurrent.setOnClickListener { fillCurrentNetworkToFields() }
        btnApply.setOnClickListener { applyConfiguration() }

        refreshStatus(syncModeSelection = true)
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
    }

    private fun updateShizukuUi() {
        when (EthernetConfigHelper.getShizukuState()) {
            EthernetConfigHelper.ShizukuState.READY -> {
                tvShizukuStatus.text = "Shizuku 免 Root：已授权就绪"
                tvShizukuStatus.setTextColor(Color.parseColor("#38BDF8"))
                btnShizukuAuth.text = "已授权"
                btnShizukuAuth.isEnabled = false
            }
            EthernetConfigHelper.ShizukuState.NO_PERMISSION -> {
                tvShizukuStatus.text = "Shizuku 服务已运行，等待授权"
                tvShizukuStatus.setTextColor(Color.parseColor("#FBBF24"))
                btnShizukuAuth.text = "请求授权"
                btnShizukuAuth.isEnabled = true
            }
            EthernetConfigHelper.ShizukuState.NOT_RUNNING -> {
                tvShizukuStatus.text = "Shizuku 未启动（免 Root 需先启动服务）"
                tvShizukuStatus.setTextColor(Color.parseColor("#9CA3AF"))
                btnShizukuAuth.text = "打开 Shizuku"
                btnShizukuAuth.isEnabled = true
            }
        }
    }

    private fun handleShizukuAction() {
        when (EthernetConfigHelper.getShizukuState()) {
            EthernetConfigHelper.ShizukuState.NO_PERMISSION -> {
                try {
                    if (Shizuku.shouldShowRequestPermissionRationale()) {
                        tvLog.text = "请在 Shizuku 管理应用 -> 授权管理中开启本应用的权限"
                    } else {
                        Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
                    }
                } catch (e: Exception) {
                    tvLog.text = "请求 Shizuku 授权失败: ${e.message}"
                }
            }
            EthernetConfigHelper.ShizukuState.NOT_RUNNING -> {
                val launchIntent: Intent? =
                    packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if (launchIntent != null) {
                    startActivity(launchIntent)
                } else {
                    tvLog.text = "未检测到 Shizuku 应用，请先安装并启动 Shizuku 服务"
                }
            }
            EthernetConfigHelper.ShizukuState.READY -> {
                updateShizukuUi()
            }
        }
    }

    private fun updateModeUi(isStatic: Boolean) {
        layoutStaticFields.visibility = if (isStatic) View.VISIBLE else View.GONE
        tvDhcpHint.visibility = if (isStatic) View.GONE else View.VISIBLE
        btnApply.text = if (isStatic) "应用自定义静态 IP" else "切换为 DHCP 自动获取"
    }

    private fun loadSavedPrefs() {
        val sp = getSharedPreferences("eth_prefs", Context.MODE_PRIVATE)
        val detected = EthernetConfigHelper.detectEthernetInterfaces()
        etInterface.setText(sp.getString("iface", detected.first()))
        etIp.setText(sp.getString("ip", "192.168.1.100"))
        etMask.setText(sp.getString("mask", "255.255.255.0"))
        etGateway.setText(sp.getString("gateway", "192.168.1.1"))
        etDns.setText(sp.getString("dns", "223.5.5.5,8.8.8.8"))
    }

    private fun savePrefs(iface: String, ip: String, mask: String, gateway: String, dns: String) {
        getSharedPreferences("eth_prefs", Context.MODE_PRIVATE).edit()
            .putString("iface", iface)
            .putString("ip", ip)
            .putString("mask", mask)
            .putString("gateway", gateway)
            .putString("dns", dns)
            .apply()
    }

    private fun fillCurrentNetworkToFields() {
        val info = latestInfo ?: return
        rbStatic.isChecked = true
        if (EthernetConfigHelper.isValidIpv4(info.ipv4)) {
            etIp.setText(info.ipv4)
        }
        etMask.setText(info.netmask)
        if (info.gateway.isNotBlank()) {
            etGateway.setText(info.gateway)
        }
        if (info.dns.isNotBlank()) {
            etDns.setText(info.dns)
        }
        tvLog.text = "已将当前网卡运行参数填入下方自定义输入框"
    }

    private fun refreshStatus(syncModeSelection: Boolean = false) {
        val iface = etInterface.text.toString().trim().ifEmpty { "eth0" }
        thread {
            val allIfaces = EthernetConfigHelper.detectEthernetInterfaces().joinToString(", ")
            val info = EthernetConfigHelper.getInterfaceInfo(this, iface)
            latestInfo = info
            runOnUiThread {
                tvModeBadge.text = info.modeLabel
                if (syncModeSelection) {
                    if (info.modeLabel.contains("DHCP")) {
                        rbDhcp.isChecked = true
                    } else if (info.modeLabel.contains("Static")) {
                        rbStatic.isChecked = true
                    }
                }
                tvStatus.text = buildString {
                    appendLine("探测有线网卡: $allIfaces")
                    appendLine("当前查询接口: ${info.name} (${if (info.isUp) "UP 已启用" else "DOWN 未启用"})")
                    appendLine("当前 IPv4   : ${info.ipv4} /${info.prefixLength}")
                    appendLine("默认网关/DNS: ${info.gateway.ifEmpty { "无" }} | ${info.dns.ifEmpty { "无" }}")
                    append("硬件 MAC    : ${info.mac}")
                }
            }
        }
    }

    private fun applyConfiguration() {
        val iface = etInterface.text.toString().trim().ifEmpty { "eth0" }
        val isStatic = rbStatic.isChecked
        val ip = etIp.text.toString().trim()
        val mask = etMask.text.toString().trim()
        val gateway = etGateway.text.toString().trim()
        val dnsRaw = etDns.text.toString().trim()
        val dnsList = dnsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }

        btnApply.isEnabled = false
        tvLog.text = if (isStatic) "正在应用自定义静态 IP..." else "正在切换为 DHCP 自动获取..."

        thread {
            val result = if (isStatic) {
                savePrefs(iface, ip, mask, gateway, dnsRaw)
                EthernetConfigHelper.applyStaticIp(this, iface, ip, mask, gateway, dnsList)
            } else {
                EthernetConfigHelper.applyDhcp(this, iface)
            }

            Thread.sleep(if (isStatic) 600 else 1500)
            runOnUiThread {
                btnApply.isEnabled = true
                tvLog.text = if (result.success) "✅ ${result.message}" else "❌ ${result.message}"
                refreshStatus()
            }
        }
    }
}
