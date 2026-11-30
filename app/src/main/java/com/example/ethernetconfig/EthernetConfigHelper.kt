package com.example.ethernetconfig

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.NetworkCapabilities
import android.os.IBinder
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections

object EthernetConfigHelper {

    data class ConfigResult(val success: Boolean, val message: String)

    data class InterfaceInfo(
        val name: String,
        val isUp: Boolean,
        val ipv4: String,
        val prefixLength: Int,
        val netmask: String,
        val gateway: String,
        val dns: String,
        val mac: String,
        val modeLabel: String
    )

    enum class ShizukuState {
        NOT_RUNNING,
        NO_PERMISSION,
        READY
    }

    fun getShizukuState(): ShizukuState {
        return try {
            if (!Shizuku.pingBinder()) {
                ShizukuState.NOT_RUNNING
            } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                ShizukuState.READY
            } else {
                ShizukuState.NO_PERMISSION
            }
        } catch (_: Throwable) {
            ShizukuState.NOT_RUNNING
        }
    }

    fun detectEthernetInterfaces(): List<String> {
        val result = mutableListOf<String>()
        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (nif in interfaces) {
                if (nif.name.startsWith("eth") || nif.name.startsWith("usb")) {
                    result.add(nif.name)
                }
            }
        } catch (_: Exception) {
        }
        return if (result.isEmpty()) listOf("eth0") else result.sorted()
    }

    @SuppressLint("WrongConstant")
    fun getInterfaceInfo(context: Context, ifaceName: String): InterfaceInfo {
        return try {
            val nif = NetworkInterface.getByName(ifaceName)
                ?: return InterfaceInfo(
                    name = ifaceName,
                    isUp = false,
                    ipv4 = "未检测到接口",
                    prefixLength = 24,
                    netmask = "255.255.255.0",
                    gateway = "",
                    dns = "",
                    mac = "未知",
                    modeLabel = "未连接"
                )
            val isUp = nif.isUp
            val mac = nif.hardwareAddress?.joinToString(":") { "%02X".format(it) } ?: "未知"
            var ipv4 = "未分配"
            var prefix = 24
            for (addr in nif.interfaceAddresses) {
                val inet = addr.address
                if (inet is Inet4Address && !inet.isLoopbackAddress) {
                    ipv4 = inet.hostAddress ?: "未分配"
                    prefix = addr.networkPrefixLength.toInt()
                    break
                }
            }

            var gateway = ""
            var dns = ""
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                @Suppress("DEPRECATION")
                for (network in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(network) ?: continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                        val lp = cm.getLinkProperties(network) ?: continue
                        if (lp.interfaceName == null || lp.interfaceName == ifaceName) {
                            for (route in lp.routes) {
                                if (route.isDefaultRoute && route.gateway is Inet4Address) {
                                    gateway = route.gateway?.hostAddress ?: ""
                                    break
                                }
                            }
                            dns = lp.dnsServers
                                .filterIsInstance<Inet4Address>()
                                .mapNotNull { it.hostAddress }
                                .joinToString(",")
                        }
                    }
                }
            } catch (_: Exception) {
            }

            val modeLabel = detectCurrentMode(context, ifaceName)
            InterfaceInfo(
                name = ifaceName,
                isUp = isUp,
                ipv4 = ipv4,
                prefixLength = prefix,
                netmask = prefixLengthToMask(prefix),
                gateway = gateway,
                dns = dns,
                mac = mac,
                modeLabel = modeLabel
            )
        } catch (e: Exception) {
            InterfaceInfo(
                name = ifaceName,
                isUp = false,
                ipv4 = "读取异常: ${e.message}",
                prefixLength = 24,
                netmask = "255.255.255.0",
                gateway = "",
                dns = "",
                mac = "未知",
                modeLabel = "未知"
            )
        }
    }

    @SuppressLint("WrongConstant")
    private fun detectCurrentMode(context: Context, ifaceName: String): String {
        try {
            val em = context.getSystemService("ethernet")
            if (em != null) {
                val getCfg = em.javaClass.methods.firstOrNull {
                    it.name == "getConfiguration" && it.parameterTypes.size == 1
                }
                val ipConfig = if (getCfg != null) {
                    getCfg.invoke(em, ifaceName)
                } else {
                    em.javaClass.methods.firstOrNull {
                        it.name == "getConfiguration" && it.parameterTypes.isEmpty()
                    }?.invoke(em)
                }
                if (ipConfig != null) {
                    val getAssign = ipConfig.javaClass.methods.firstOrNull { it.name == "getIpAssignment" }
                    val assign = getAssign?.invoke(ipConfig)?.toString()
                    if (assign == "STATIC") return "静态 IP (Static)"
                    if (assign == "DHCP") return "自动获取 (DHCP)"
                }
            }
        } catch (_: Exception) {
        }
        val sp = context.getSharedPreferences("eth_prefs", Context.MODE_PRIVATE)
        val savedMode = sp.getString("last_applied_mode_$ifaceName", null)
        return when (savedMode) {
            "STATIC" -> "静态 IP (Static)"
            "DHCP" -> "自动获取 (DHCP)"
            else -> "已就绪"
        }
    }

    fun isValidIpv4(ip: String): Boolean {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        return parts.all { part ->
            val num = part.toIntOrNull() ?: return false
            num in 0..255 && part == num.toString()
        }
    }

    fun maskToPrefixLength(mask: String): Int? {
        if (!isValidIpv4(mask)) return null
        val parts = mask.trim().split(".").map { it.toInt() }
        val binary = parts.joinToString("") { it.toString(2).padStart(8, '0') }
        if (!binary.matches(Regex("^1*0*$"))) return null
        return binary.count { it == '1' }
    }

    fun prefixLengthToMask(prefix: Int): String {
        val clamped = prefix.coerceIn(0, 32)
        val maskInt = if (clamped == 0) 0 else (-1 shl (32 - clamped))
        return listOf(
            (maskInt ushr 24) and 0xFF,
            (maskInt ushr 16) and 0xFF,
            (maskInt ushr 8) and 0xFF,
            maskInt and 0xFF
        ).joinToString(".")
    }

    fun applyStaticIp(
        context: Context,
        iface: String,
        ip: String,
        mask: String,
        gateway: String,
        dnsList: List<String>
    ): ConfigResult {
        if (!isValidIpv4(ip)) return ConfigResult(false, "IPv4 地址格式无效")
        val prefix = maskToPrefixLength(mask) ?: return ConfigResult(false, "子网掩码格式无效")
        if (gateway.isNotBlank() && !isValidIpv4(gateway)) {
            return ConfigResult(false, "网关地址格式无效")
        }
        for (dns in dnsList) {
            if (!isValidIpv4(dns)) return ConfigResult(false, "DNS 地址格式无效: $dns")
        }

        // 1. 优先尝试原生系统 EthernetManager（系统签名 / priv-app 下可重启持久化）
        val sysResult = applyViaNativeEthernetManager(
            context = context,
            iface = iface,
            isStatic = true,
            ip = ip,
            prefix = prefix,
            gateway = gateway,
            dnsList = dnsList
        )
        if (sysResult.success) {
            saveAppliedMode(context, iface, "STATIC")
            return sysResult
        }

        // 2. 尝试 Shizuku 免 Root 引擎（先走 ShizukuBinderWrapper 调用 IEthernetManager，失败则走 Shizuku Shell 命令）
        var shizukuFeedback = "Shizuku 未运行或未授权"
        if (getShizukuState() == ShizukuState.READY) {
            val binderRes = applyViaShizukuEthernetBinder(
                iface = iface,
                isStatic = true,
                ip = ip,
                prefix = prefix,
                gateway = gateway,
                dnsList = dnsList
            )
            if (binderRes.success) {
                saveAppliedMode(context, iface, "STATIC")
                return binderRes
            }

            val shellRes = applyStaticViaShizukuShell(iface, ip, prefix, gateway, dnsList)
            if (shellRes.success) {
                saveAppliedMode(context, iface, "STATIC")
                return shellRes
            }
            shizukuFeedback = "Binder: ${binderRes.message} | Shell: ${shellRes.message}"
        }

        // 3. 回退到 Root (su) 底层网络栈命令
        val cmds = buildStaticShellCommands(iface, ip, prefix, gateway, dnsList)
        val rootResult = runRootCommands(cmds)
        return if (rootResult.success) {
            saveAppliedMode(context, iface, "STATIC")
            ConfigResult(true, "已切换为静态 IP: $ip/$prefix（Root 模式实时生效）")
        } else {
            ConfigResult(
                false,
                "设置失败（请先授权 Shizuku，或使用 Root / 系统签名）
" +
                    "• Shizuku 反馈: $shizukuFeedback
" +
                    "• 系统API反馈: ${sysResult.message}
" +
                    "• Root 反馈: ${rootResult.message}"
            )
        }
    }

    fun applyDhcp(context: Context, iface: String): ConfigResult {
        // 1. 优先尝试原生系统 EthernetManager
        val sysResult = applyViaNativeEthernetManager(
            context = context,
            iface = iface,
            isStatic = false,
            ip = "",
            prefix = 24,
            gateway = "",
            dnsList = emptyList()
        )
        if (sysResult.success) {
            saveAppliedMode(context, iface, "DHCP")
            return sysResult
        }

        // 2. 尝试 Shizuku 免 Root 引擎
        var shizukuFeedback = "Shizuku 未运行或未授权"
        if (getShizukuState() == ShizukuState.READY) {
            val binderRes = applyViaShizukuEthernetBinder(
                iface = iface,
                isStatic = false,
                ip = "",
                prefix = 24,
                gateway = "",
                dnsList = emptyList()
            )
            if (binderRes.success) {
                saveAppliedMode(context, iface, "DHCP")
                return binderRes
            }

            val shellRes = applyDhcpViaShizukuShell(iface)
            if (shellRes.success) {
                saveAppliedMode(context, iface, "DHCP")
                return shellRes
            }
            shizukuFeedback = "Binder: ${binderRes.message} | Shell: ${shellRes.message}"
        }

        // 3. 回退到 Root (su)
        val cmds = buildDhcpShellCommands(iface)
        val rootResult = runRootCommands(cmds)
        return if (rootResult.success) {
            saveAppliedMode(context, iface, "DHCP")
            ConfigResult(true, "已切换 $iface 为 DHCP 自动获取模式（Root 模式）")
        } else {
            ConfigResult(
                false,
                "切换 DHCP 失败（请先授权 Shizuku，或使用 Root / 系统签名）
" +
                    "• Shizuku 反馈: $shizukuFeedback
" +
                    "• 系统API反馈: ${sysResult.message}
" +
                    "• Root 反馈: ${rootResult.message}"
            )
        }
    }

    private fun saveAppliedMode(context: Context, iface: String, mode: String) {
        context.getSharedPreferences("eth_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("last_applied_mode_$iface", mode)
            .apply()
    }

    /**
     * 通过 ShizukuBinderWrapper 代理调用系统 IEthernetManager 服务（免 Root 直接走系统框架配置）
     */
    private fun applyViaShizukuEthernetBinder(
        iface: String,
        isStatic: Boolean,
        ip: String,
        prefix: Int,
        gateway: String,
        dnsList: List<String>
    ): ConfigResult {
        return try {
            val rawBinder = SystemServiceHelper.getSystemService("ethernet")
                ?: return ConfigResult(false, "系统未注册 ethernet Binder 服务")
            val wrappedBinder = ShizukuBinderWrapper(rawBinder)
            val stubClass = Class.forName("android.net.IEthernetManager\$Stub")
            val iEthernetManager = stubClass
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, wrappedBinder)
                ?: return ConfigResult(false, "无法获取 IEthernetManager 代理")

            val ipConfigObj = createIpConfigurationObject(isStatic, ip, prefix, gateway, dnsList)
            val ipConfigClass = Class.forName("android.net.IpConfiguration")

            val updateMethod = iEthernetManager.javaClass.methods.firstOrNull {
                it.name == "updateConfiguration"
            }
            if (updateMethod != null) {
                val reqBuilderClass = Class.forName("android.net.EthernetNetworkUpdateRequest\$Builder")
                val reqBuilder = reqBuilderClass.getConstructor().newInstance()
                reqBuilderClass.getMethod("setIpConfiguration", ipConfigClass)
                    .invoke(reqBuilder, ipConfigObj)
                val requestObj = reqBuilderClass.getMethod("build").invoke(reqBuilder)
                updateMethod.invoke(iEthernetManager, iface, requestObj, null)
            } else {
                val setMethod = iEthernetManager.javaClass.getMethod(
                    "setConfiguration",
                    String::class.java,
                    ipConfigClass
                )
                setMethod.invoke(iEthernetManager, iface, ipConfigObj)
            }

            ConfigResult(
                true,
                if (isStatic) "已通过 Shizuku 系统框架写入静态 IP: $ip/$prefix"
                else "已通过 Shizuku 系统框架切换为 DHCP 自动获取"
            )
        } catch (e: Exception) {
            val cause = e.cause?.message ?: e.message ?: "Binder 调用被拒绝"
            ConfigResult(false, cause)
        }
    }

    private fun applyStaticViaShizukuShell(
        iface: String,
        ip: String,
        prefix: Int,
        gateway: String,
        dnsList: List<String>
    ): ConfigResult {
        val cmds = buildStaticShellCommands(iface, ip, prefix, gateway, dnsList)
        val res = runShizukuShellCommands(cmds)
        return if (res.success) {
            ConfigResult(true, "已通过 Shizuku 权限切换为静态 IP: $ip/$prefix")
        } else {
            res
        }
    }

    private fun applyDhcpViaShizukuShell(iface: String): ConfigResult {
        val cmds = buildDhcpShellCommands(iface)
        val res = runShizukuShellCommands(cmds)
        return if (res.success) {
            ConfigResult(true, "已通过 Shizuku 权限切换 $iface 为 DHCP 自动获取")
        } else {
            res
        }
    }

    private fun buildStaticShellCommands(
        iface: String,
        ip: String,
        prefix: Int,
        gateway: String,
        dnsList: List<String>
    ): List<String> {
        val cmds = mutableListOf(
            "killall dhcpcd 2>/dev/null || true",
            "ip link set $iface up",
            "ip addr flush dev $iface",
            "ip addr add $ip/$prefix dev $iface"
        )
        if (gateway.isNotBlank()) {
            cmds.add("ip route replace default via $gateway dev $iface")
            cmds.add("ip rule add from all lookup main pref 9999 2>/dev/null || true")
        }
        if (dnsList.isNotEmpty()) {
            val dnsArgs = dnsList.joinToString(" ")
            cmds.add("ndc resolver setnetdns $iface "" $dnsArgs 2>/dev/null || true")
            cmds.add("setprop net.dns1 ${dnsList[0]}")
            if (dnsList.size > 1) {
                cmds.add("setprop net.dns2 ${dnsList[1]}")
            }
        }
        return cmds
    }

    private fun buildDhcpShellCommands(iface: String): List<String> {
        return listOf(
            "ip addr flush dev $iface",
            "ip route del default dev $iface 2>/dev/null || true",
            "ip link set $iface down",
            "sleep 1",
            "ip link set $iface up",
            "ndc interface setcfg $iface dhcp 2>/dev/null || dhcpcd -n $iface 2>/dev/null || true"
        )
    }

    private fun runShizukuShellCommands(commands: List<String>): ConfigResult {
        return try {
            val script = commands.joinToString(" && ")
            val newProcessMethod = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            newProcessMethod.isAccessible = true
            val process = newProcessMethod.invoke(
                null,
                arrayOf("sh", "-c", script),
                null,
                null
            ) as Process
            val exitCode = process.waitFor()
            val errText = process.errorStream.bufferedReader().readText().trim()
            if (exitCode == 0) {
                ConfigResult(true, "OK")
            } else {
                ConfigResult(false, errText.ifBlank { "Shizuku Shell 退出码: $exitCode" })
            }
        } catch (e: Exception) {
            val cause = e.cause?.message ?: e.message ?: "Shizuku Shell 执行异常"
            ConfigResult(false, cause)
        }
    }

    @SuppressLint("WrongConstant")
    private fun applyViaNativeEthernetManager(
        context: Context,
        iface: String,
        isStatic: Boolean,
        ip: String,
        prefix: Int,
        gateway: String,
        dnsList: List<String>
    ): ConfigResult {
        return try {
            val em = context.getSystemService("ethernet")
                ?: return ConfigResult(false, "当前系统未暴露 ethernet 服务")

            val ipConfigClass = Class.forName("android.net.IpConfiguration")
            val ipConfigObj = createIpConfigurationObject(isStatic, ip, prefix, gateway, dnsList)

            val updateMethod = em.javaClass.methods.firstOrNull { it.name == "updateConfiguration" }
            if (updateMethod != null) {
                val reqBuilderClass = Class.forName("android.net.EthernetNetworkUpdateRequest\$Builder")
                val reqBuilder = reqBuilderClass.getConstructor().newInstance()
                reqBuilderClass.getMethod("setIpConfiguration", ipConfigClass)
                    .invoke(reqBuilder, ipConfigObj)
                val requestObj = reqBuilderClass.getMethod("build").invoke(reqBuilder)
                updateMethod.invoke(em, iface, requestObj, null, null)
            } else {
                val setMethod = em.javaClass.getMethod(
                    "setConfiguration",
                    String::class.java,
                    ipConfigClass
                )
                setMethod.invoke(em, iface, ipConfigObj)
            }

            ConfigResult(
                true,
                if (isStatic) "已通过系统签名 EthernetManager 写入静态 IP ($ip/$prefix)"
                else "已通过系统签名 EthernetManager 切换为 DHCP 自动获取"
            )
        } catch (e: Exception) {
            val cause = e.cause?.message ?: e.message ?: "反射调用被拒绝"
            ConfigResult(false, cause)
        }
    }

    private fun createIpConfigurationObject(
        isStatic: Boolean,
        ip: String,
        prefix: Int,
        gateway: String,
        dnsList: List<String>
    ): Any {
        val ipConfigClass = Class.forName("android.net.IpConfiguration")
        val ipAssignmentClass = Class.forName("android.net.IpConfiguration\$IpAssignment")
        val proxySettingsClass = Class.forName("android.net.IpConfiguration\$ProxySettings")

        val assignmentEnum = java.lang.Enum.valueOf(
            ipAssignmentClass.asSubclass(Enum::class.java),
            if (isStatic) "STATIC" else "DHCP"
        )
        val proxyNoneEnum = java.lang.Enum.valueOf(
            proxySettingsClass.asSubclass(Enum::class.java),
            "NONE"
        )

        val staticIpObj: Any? = if (isStatic) {
            buildStaticIpConfiguration(ip, prefix, gateway, dnsList)
        } else {
            null
        }

        return try {
            val builderClass = Class.forName("android.net.IpConfiguration\$Builder")
            val builder = builderClass.getConstructor().newInstance()
            builderClass.getMethod(
                "setStaticIpConfiguration",
                Class.forName("android.net.StaticIpConfiguration")
            ).invoke(builder, staticIpObj)
            builderClass.getMethod("build").invoke(builder)
        } catch (_: ClassNotFoundException) {
            val ipConfig = ipConfigClass.getConstructor().newInstance()
            ipConfigClass.getMethod("setIpAssignment", ipAssignmentClass)
                .invoke(ipConfig, assignmentEnum)
            ipConfigClass.getMethod("setProxySettings", proxySettingsClass)
                .invoke(ipConfig, proxyNoneEnum)
            if (staticIpObj != null) {
                ipConfigClass.getMethod("setStaticIpConfiguration", staticIpObj.javaClass)
                    .invoke(ipConfig, staticIpObj)
            }
            ipConfig
        }
    }

    private fun buildStaticIpConfiguration(
        ip: String,
        prefix: Int,
        gateway: String,
        dnsList: List<String>
    ): Any {
        val staticIpClass = Class.forName("android.net.StaticIpConfiguration")
        val inetIp = InetAddress.getByName(ip)
        val linkAddress = LinkAddress::class.java
            .getConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
            .newInstance(inetIp, prefix)
        val inetGateway = if (gateway.isNotBlank()) InetAddress.getByName(gateway) else null
        val dnsInetList = dnsList.map { InetAddress.getByName(it) }

        return try {
            val builderClass = Class.forName("android.net.StaticIpConfiguration\$Builder")
            val builder = builderClass.getConstructor().newInstance()
            builderClass.getMethod("setIpAddress", LinkAddress::class.java)
                .invoke(builder, linkAddress)
            if (inetGateway != null) {
                builderClass.getMethod("setGateway", InetAddress::class.java)
                    .invoke(builder, inetGateway)
            }
            if (dnsInetList.isNotEmpty()) {
                builderClass.getMethod("setDnsServers", Iterable::class.java)
                    .invoke(builder, dnsInetList)
            }
            builderClass.getMethod("build").invoke(builder)
        } catch (_: ClassNotFoundException) {
            val obj = staticIpClass.getConstructor().newInstance()
            staticIpClass.getField("ipAddress").set(obj, linkAddress)
            if (inetGateway != null) {
                staticIpClass.getField("gateway").set(obj, inetGateway)
            }
            @Suppress("UNCHECKED_CAST")
            val targetDns = staticIpClass.getField("dnsServers").get(obj) as MutableList<InetAddress>
            targetDns.addAll(dnsInetList)
            obj
        }
    }

    private fun runRootCommands(commands: List<String>): ConfigResult {
        return try {
            val process = Runtime.getRuntime().exec("su")
            DataOutputStream(process.outputStream).use { os ->
                for (cmd in commands) {
                    os.writeBytes("$cmd
")
                }
                os.writeBytes("exit
")
                os.flush()
            }
            val exitCode = process.waitFor()
            val errText = process.errorStream.bufferedReader().readText().trim()
            if (exitCode == 0) {
                ConfigResult(true, "OK")
            } else {
                ConfigResult(false, errText.ifBlank { "su 退出码: $exitCode" })
            }
        } catch (e: Exception) {
            ConfigResult(false, "无法获取 su 权限: ${e.message}")
        }
    }
}
