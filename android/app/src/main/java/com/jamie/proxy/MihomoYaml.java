package com.jamie.proxy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * mihomo 配置路：托管模型（generateManaged 的 sing-box JSON）
 * 等价生成 Clash YAML 原生直喂。规则/模式/预置开关与
 * sing-box 路同一 Prefs 状态，不另设一套。
 * DNS 与路由同序（托管 diff 教训）：服务域名 FakeIP，
 * geosite-cn 只进 fake-ip-filter 的直连侧。
 * v0.67 对照官方全量示例补缺：dns.listen、tcp 劫持、
 * sniffer sniff 段、find-process-mode。
 * v0.69：global-client-fingerprint 上游已移除，改节点级；
 * respect-rules 循环致国外 DoH 直连/绕回超时，改显式分工。
 * v0.68：上游 inet4-address 字段被注释、parseTun 写死
 * TUN 地址 = fake-ip-range 首址/30（198.18.0.1/30），
 * YAML 不写 inet4-address，builder 同址，池从 .4 分。
 */
final class MihomoYaml {
    private MihomoYaml() {}

    static final class Result {
        String yaml;
        String entryGroup = "";
        int skippedNodes;
        /** 组 -> 托管 default（Clash 名，direct 已转 DIRECT）。
         *  YAML 无 default 字段，旧版丢弃后组落首成员，
         *  首成员 DIRECT 时 FakeIP 流量直连必死。 */
        final Map<String, String> selections =
                new LinkedHashMap<>();
    }

    private static final String[][] SERVICES = {
            {"ai", "category-ai-!cn"}, {"youtube", "youtube"},
            {"google", "google"}, {"telegram", "telegram"},
            {"github", "github"}, {"microsoft", "microsoft"},
            {"apple", "apple"}, {"steam", "steam"},
            {"tiktok", "tiktok"},
    };
    private static final String[] CC_HOSTS = {
            "connectivitycheck.gstatic.com",
            "connectivitycheck.android.com",
            "captive.apple.com",
            "www.msftconnecttest.com",
            "ipv6.msftconnecttest.com",
            "detectportal.firefox.com",
    };

    static Result build(Context c, String content, String configId,
                        int tunFd, String secret) throws Exception {
        return build(c, content, configId, tunFd, secret, 0);
    }

    static Result build(Context c, String content, String configId,
                        int tunFd, String secret,
                        int controllerPort) throws Exception {
        String managed = Store.generateManaged(c, content, configId);
        JSONObject root = new JSONObject(managed);
        JSONArray outs = root.optJSONArray("outbounds");
        if (outs == null) throw new Exception("no outbounds");

        List<JSONObject> nodes = new ArrayList<>();
        List<JSONObject> groups = new ArrayList<>();
        java.util.Set<String> nodeTags = new java.util.HashSet<>();
        java.util.Set<String> groupTags = new java.util.HashSet<>();
        for (int i = 0; i < outs.length(); i++) {
            JSONObject o = outs.optJSONObject(i);
            if (o == null) continue;
            String type = o.optString("type");
            if ("selector".equals(type) || "urltest".equals(type)) {
                groups.add(o);
                groupTags.add(o.optString("tag"));
            } else if (!"direct".equals(type) && !"block".equals(type)
                    && !"dns".equals(type)) {
                nodes.add(o);
                nodeTags.add(o.optString("tag"));
            }
        }
        if (nodes.isEmpty()) throw new Exception("no nodes");
        String entry = "";
        JSONObject route = root.optJSONObject("route");
        if (route != null) entry = route.optString("final");
        if (!groupTags.contains(entry)) {
            entry = groups.isEmpty() ? nodes.get(0).optString("tag")
                    : groups.get(0).optString("tag");
        }

        Result r = new Result();
        r.entryGroup = entry;
        StringBuilder y = new StringBuilder();
        int mode = Prefs.mode(c);
        y.append("mixed-port: 0\n");
        y.append("allow-lan: false\n");
        y.append("mode: ").append(mode == 1 ? "global"
                : mode == 2 ? "direct" : "rule").append('\n');
        y.append("log-level: warning\n");
        y.append("ipv6: ").append(Prefs.tunIpv6(c)).append('\n');
        // 控制端口每次启动分配空闲口：固定 19090 时新旧包
        // 共存（com.jamie.proxy + com.jamie.prowl）旧版
        // mihomo 占口，新版 API 验证撞旧 secret 必 401
        // 回退 sing-box，表现为只有 mihomo 跑不了。
        y.append("external-controller: 127.0.0.1:")
                .append(controllerPort > 0 ? controllerPort
                        : 19090).append('\n');
        y.append("secret: ").append(q(secret)).append('\n');
        y.append("unified-delay: true\n");
        y.append("find-process-mode: strict\n");
        y.append("tcp-concurrent: true\n");
        y.append("geodata-mode: false\n");
        y.append("geo-auto-update: false\n");
        y.append("profile:\n  store-selected: false\n"
                + "  store-fake-ip: true\n");
        // TUN 不走 YAML（v0.74 吸收 ClashH/CMFA 结构）：
        // 桥内直调 sing_tun.New 传 fd，参数自定
        // 172.19.0.1/30、gVisor、MTU 1400、endpoint-
        // independent-nat false。YAML 路 parseTun 写死
        // 198.18.0.1/30（v0.67 bind 失败），且 stack/
        // mtu/nat 口径与已验证配置相反（谷歌打不开）。
        // enable:false 让 ApplyConfig 不 ReCreateTun。
        y.append("tun:\n  enable: false\n");
        // DNS：FakeIP 与路由同序。cn 直连域名进 filter 拿真实
        // IP，服务域名不在 filter 里一律 FakeIP 代理端解析。
        y.append("dns:\n  enable: true\n");
        // listen 置空（v0.74 ClashH 口径）：劫持查询由
        // TUN handler 直接 relay 给 resolver 应答，
        // 不开监听端口。
        y.append("  ipv6: ").append(Prefs.tunIpv6(c))
                .append('\n');
        // respect-rules 开时 fallback 的 1.1.1.1 连接按规则
        // 落 MATCH 代理组，而 UDP 出站又等它先解析目标域名，
        // 互相等待至 deadline（v0.68 真机）。关掉后显式分工：
        // nameserver/direct 纯 IP 国内直连，fallback 带
        // #入口组 明确走代理组解析国外域名，不绕规则。
        y.append("  respect-rules: false\n");
        y.append("  enhanced-mode: ").append(mode == 2 ? "redir-host" : "fake-ip").append('\n');
        y.append("  fake-ip-range: 198.18.0.1/16\n");
        y.append("  fake-ip-filter:\n");
        for (String h : CC_HOSTS) {
            y.append("    - ").append(q(h)).append('\n');
        }
        // 模式最高：智能国内直连恒定进 filter 拿真实 IP
        if (mode == 0) {
            y.append("    - 'geosite:cn'\n");
        }
        y.append("  default-nameserver:\n    - 223.5.5.5\n"
                + "    - 119.29.29.29\n");
        // v0.74 回到国内 DoH + fake-ip（ClashH 口径）：
        // v0.71 国外 DoH 走入口组是 protect 缺失时
        // 的误判补丁——当时下行极小主因出站回环被
        // 取消，不能全怪 DNS。fake-ip 下代理域名由
        // 节点端解析，国内 DoH 只答直连/规则判定，
        // 无 fallback 二选一、无解析等代理的环。
        y.append("  nameserver:\n"
                + "    - https://doh.pub/dns-query\n"
                + "    - https://dns.alidns.com/dns-query\n");
        // 节点域名用纯 IP 引导解析，不依赖 DoH/代理先通。
        y.append("  proxy-server-nameserver:\n"
                + "    - 223.5.5.5\n    - 119.29.29.29\n");
        y.append("  direct-nameserver:\n    - 223.5.5.5\n"
                + "    - 119.29.29.29\n");
        // sniffer 必须给 sniff 段才真嗅探（旧版只有开关，
        // 纯 IP 连接恢复不出域名）；fake-ip 下
        // force-dns-mapping 关、override-destination 关，
        // HTTP 例外开（官方示例口径）。
        y.append("sniffer:\n  enable: true\n"
                + "  force-dns-mapping: false\n"
                + "  parse-pure-ip: true\n"
                + "  override-destination: false\n"
                + "  sniff:\n"
                + "    HTTP:\n      ports: [80, 8080-8880]\n"
                + "      override-destination: true\n"
                + "    TLS:\n      ports: [443, 8443]\n"
                + "    QUIC:\n      ports: [443, 8443]\n");

        // 节点
        y.append("proxies:\n");
        java.util.Set<String> okTags = new java.util.HashSet<>();
        for (JSONObject o : nodes) {
            Map<String, Object> p = convertNode(o);
            if (p == null) {
                r.skippedNodes++;
                continue;
            }
            okTags.add(o.optString("tag"));
            emitMap(y, p, 2, true);
        }
        if (okTags.isEmpty()) throw new Exception("no supported nodes");
        // 分组：selector 原样；urltest 转 url-test（内核持续
        // 选优，mihomo 原生能力）；auto/fallback 壳管理组在
        // 托管模型里是 selector，mihomo 路保持 selector，
        // 测速后由壳选最低（与 sing-box 路同逻辑）。
        y.append("proxy-groups:\n");
        for (JSONObject g : groups) {
            String tag = g.optString("tag");
            JSONArray members = g.optJSONArray("outbounds");
            List<String> mem = new ArrayList<>();
            if (members != null) {
                for (int i = 0; i < members.length(); i++) {
                    String m = members.optString(i);
                    if ("direct".equals(m)) m = "DIRECT";
                    else if ("block".equals(m)) m = "REJECT";
                    if (okTags.contains(m) || groupTags.contains(m)
                            || "DIRECT".equals(m)
                            || "REJECT".equals(m)) {
                        if (!mem.contains(m)) mem.add(m);
                    }
                }
            }
            if (mem.isEmpty()) continue;
            // 托管 default 真落地：记录选择供启动后 PUT，
            // 并把 default 提到首位（select 组默认选首成员，
            // 双保险；store-selected 关，旧 profile 不抢）。
            String def = g.optString("default");
            if ("direct".equals(def)) def = "DIRECT";
            else if ("block".equals(def)) def = "REJECT";
            if (mem.contains(def)) {
                r.selections.put(tag, def);
                mem.remove(def);
                mem.add(0, def);
            }
            y.append("  - name: ").append(q(tag)).append('\n');
            boolean isUrlTest = "urltest".equals(g.optString("type"));
            y.append("    type: ")
                    .append(isUrlTest ? "url-test" : "select")
                    .append('\n');
            if (isUrlTest) {
                y.append("    url: https://www.gstatic.com"
                        + "/generate_204\n    interval: 180\n");
            }
            y.append("    proxies:\n");
            for (String m : mem) {
                y.append("      - ").append(q(m)).append('\n');
            }
        }

        // 规则：与 sing-box 路同开关同顺序
        y.append("rules:\n");
        List<String> rules = new ArrayList<>();
        for (String h : CC_HOSTS) {
            rules.add("DOMAIN," + h + ",DIRECT");
        }
        if (mode == 0 && Prefs.rulesMaster(c)) {
            if (Prefs.ruleCategoryOn(c, "custom")) {
                addCustomRules(c, entry, rules);
            }
            if (Prefs.blockQuic(c)) {
                rules.add("AND,((NETWORK,UDP),(DST-PORT,443)),REJECT");
            }
            if (Prefs.ruleCategoryOn(c, "service")) {
                java.util.Set<String> services =
                        Prefs.overrideServices(c);
                for (String[] svc : SERVICES) {
                    if (services.contains(svc[0])
                            || Prefs.serviceOn(c, svc[0])) {
                        rules.add("GEOSITE," + svc[1] + "," + entry);
                    }
                }
                if (Prefs.serviceOn(c, "fcm")) {
                    rules.add("DOMAIN-SUFFIX,fcm.googleapis.com,"
                            + entry);
                    rules.add("DOMAIN-SUFFIX,mtalk.google.com,"
                            + entry);
                }
            }
            // GEOIP 不带 no-resolve：FakeIP 目标 198.18 段
            // 本身可能被 private 集收录，no-resolve 会把
            // 国外域名连接误判直连到假 IP。先解析真实 IP
            // 再判（解析走 nameserver-policy 分工）。
            if (Prefs.adBlock(c)) {
                rules.add("GEOSITE,category-ads-all,REJECT");
            }
        }
        if (mode == 0) {
            // 模式最高：智能国内直连不被绕过/总开关压过
            rules.add("GEOIP,private,DIRECT");
            rules.add("GEOSITE,cn,DIRECT");
            rules.add("GEOIP,cn,DIRECT");
        }
        rules.add("MATCH," + (mode == 2 ? "DIRECT" : entry));
        for (String rule : rules) {
            y.append("  - ").append(q(rule)).append('\n');
        }
        r.yaml = y.toString();
        return r;
    }

    private static void addCustomRules(Context c, String entry,
                                       List<String> rules) {
        try {
            JSONArray arr = CustomRoutes.load(c);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !o.optBoolean("enabled", true)) {
                    continue;
                }
                String action = o.optString("action", "proxy");
                String dest = "direct".equals(action) ? "DIRECT"
                        : "block".equals(action) ? "REJECT" : entry;
                JSONArray domains = o.optJSONArray("domains");
                if (domains != null) {
                    for (int j = 0; j < domains.length(); j++) {
                        rules.add("DOMAIN-SUFFIX,"
                                + domains.optString(j) + "," + dest);
                    }
                }
                JSONArray cidrs = o.optJSONArray("cidrs");
                if (cidrs != null) {
                    for (int j = 0; j < cidrs.length(); j++) {
                        String cidr = cidrs.optString(j);
                        rules.add((cidr.contains(":")
                                ? "IP-CIDR6," : "IP-CIDR,")
                                + cidr + "," + dest + ",no-resolve");
                    }
                }
                JSONArray apps = o.optJSONArray("apps");
                if (apps != null) {
                    for (int j = 0; j < apps.length(); j++) {
                        rules.add("PROCESS-NAME,"
                                + apps.optString(j) + "," + dest);
                    }
                }
            }
        } catch (Throwable ignored) { }
    }

    /** sing-box outbound -> mihomo proxy；不支持返回 null 计数。 */
    private static Map<String, Object> convertNode(JSONObject o) {
        String type = o.optString("type");
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", o.optString("tag"));
        p.put("server", o.optString("server"));
        p.put("port", o.optInt("server_port"));
        // sing-box network=tcp 表示节点不支持 UDP，
        // 不硬开（旧版一律 true，UDP 连接发进黑洞）。
        p.put("udp", !"tcp".equals(o.optString("network")));
        JSONObject tls = o.optJSONObject("tls");
        JSONObject transport = o.optJSONObject("transport");
        switch (type) {
            case "vless":
                p.put("type", "vless");
                p.put("uuid", o.optString("uuid"));
                p.put("encryption", "");
                if (!o.optString("flow").isEmpty()) {
                    p.put("flow", o.optString("flow"));
                }
                if (!o.optString("packet_encoding").isEmpty()) {
                    p.put("packet-encoding",
                            o.optString("packet_encoding"));
                } else if (!"tcp".equals(o.optString("network"))) {
                    // vless UDP 无 packet-encoding 时 mihomo
                    // 走裸 UDP 中继，Xray 系服务端不认、QUIC
                    // 包进黑洞（TCP 通、谷歌打不开形态）。
                    // 主流口径默认 xudp，与 Clash 订阅转换
                    // 缺省一致；节点明示 tcp 时不补。
                    p.put("packet-encoding", "xudp");
                }
                break;
            case "vmess":
                p.put("type", "vmess");
                p.put("uuid", o.optString("uuid"));
                p.put("alterId", o.optInt("alter_id"));
                p.put("cipher", o.optString("security", "auto"));
                break;
            case "trojan":
                p.put("type", "trojan");
                p.put("password", o.optString("password"));
                break;
            case "shadowsocks": {
                p.put("type", "ss");
                p.put("cipher", o.optString("method"));
                p.put("password", o.optString("password"));
                // plugin 丢弃=节点假通无流量（与 SubParser
                // 同教训）；sing-box plugin_opts 是 k=v;k=v
                // 字符串，mihomo 要 plugin-opts 映射。
                String plugin = o.optString("plugin").trim();
                if (!plugin.isEmpty()) {
                    p.put("plugin", plugin);
                    Map<String, Object> opts =
                            new LinkedHashMap<>();
                    for (String kv : o.optString("plugin_opts")
                            .split(";")) {
                        int eq = kv.indexOf('=');
                        if (eq > 0) {
                            opts.put(kv.substring(0, eq).trim(),
                                    kv.substring(eq + 1).trim());
                        }
                    }
                    if (!opts.isEmpty()) {
                        p.put("plugin-opts", opts);
                    }
                }
                break;
            }
            case "hysteria2": {
                p.put("type", "hysteria2");
                p.put("password", o.optString("password"));
                JSONObject obfs = o.optJSONObject("obfs");
                if (obfs != null) {
                    p.put("obfs", obfs.optString("type"));
                    p.put("obfs-password",
                            obfs.optString("password"));
                }
                if (o.optInt("up_mbps") > 0) {
                    p.put("up", o.optInt("up_mbps") + " Mbps");
                }
                if (o.optInt("down_mbps") > 0) {
                    p.put("down", o.optInt("down_mbps") + " Mbps");
                }
                break;
            }
            case "tuic":
                p.put("type", "tuic");
                p.put("uuid", o.optString("uuid"));
                p.put("password", o.optString("password"));
                if (!o.optString("congestion_control").isEmpty()) {
                    p.put("congestion-controller",
                            o.optString("congestion_control"));
                }
                break;
            case "anytls":
                p.put("type", "anytls");
                p.put("password", o.optString("password"));
                break;
            case "wireguard": {
                p.put("type", "wireguard");
                p.put("private-key", o.optString("private_key"));
                JSONArray peers = o.optJSONArray("peers");
                if (peers != null && peers.length() > 0) {
                    JSONObject peer = peers.optJSONObject(0);
                    if (peer != null) {
                        p.put("public-key",
                                peer.optString("public_key"));
                        if (!peer.optString("pre_shared_key")
                                .isEmpty()) {
                            p.put("pre-shared-key",
                                    peer.optString("pre_shared_key"));
                        }
                    }
                }
                JSONArray addr = o.optJSONArray("address");
                if (addr != null && addr.length() > 0) {
                    p.put("ip", addr.optString(0).split("/")[0]);
                }
                break;
            }
            default:
                return null;
        }
        if (tls != null && tls.optBoolean("enabled", true)) {
            p.put("tls", true);
            String sni = tls.optString("server_name");
            if (!sni.isEmpty()) {
                p.put("sni", sni);
                p.put("servername", sni);
            }
            if (tls.optBoolean("insecure")) {
                p.put("skip-cert-verify", true);
            }
            JSONArray alpn = tls.optJSONArray("alpn");
            if (alpn != null && alpn.length() > 0) {
                List<String> list = new ArrayList<>();
                for (int i = 0; i < alpn.length(); i++) {
                    list.add(alpn.optString(i));
                }
                p.put("alpn", list);
            }
            JSONObject reality = tls.optJSONObject("reality");
            if (reality != null && reality.optBoolean("enabled")) {
                Map<String, Object> opts = new LinkedHashMap<>();
                opts.put("public-key",
                        reality.optString("public_key"));
                opts.put("short-id",
                        reality.optString("short_id"));
                p.put("reality-opts", opts);
            }
            JSONObject utls = tls.optJSONObject("utls");
            if (utls != null && utls.optBoolean("enabled")) {
                p.put("client-fingerprint",
                        utls.optString("fingerprint", "chrome"));
            } else if ("vless".equals(type)
                    || "vmess".equals(type)
                    || "trojan".equals(type)
                    || "anytls".equals(type)) {
                // global-client-fingerprint 上游已移除
                // （v0.68 真机 error），节点级补 chrome，
                // Reality 无指纹出站直接失败。
                p.put("client-fingerprint", "chrome");
            }
        }
        if (transport != null) {
            String tt = transport.optString("type");
            if ("ws".equals(tt)) {
                p.put("network", "ws");
                Map<String, Object> opts = new LinkedHashMap<>();
                opts.put("path", transport.optString("path", "/"));
                JSONObject headers =
                        transport.optJSONObject("headers");
                if (headers != null && headers.length() > 0) {
                    Map<String, Object> h = new LinkedHashMap<>();
                    java.util.Iterator<String> keys = headers.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        h.put(k, headers.optString(k));
                    }
                    opts.put("headers", h);
                }
                if (transport.optInt("max_early_data") > 0) {
                    opts.put("max-early-data",
                            transport.optInt("max_early_data"));
                }
                if (!transport.optString(
                        "early_data_header_name").isEmpty()) {
                    opts.put("early-data-header-name",
                            transport.optString(
                                    "early_data_header_name"));
                }
                p.put("ws-opts", opts);
            } else if ("httpupgrade".equals(tt)) {
                // mihomo 无 httpupgrade transport 名，用
                // ws + v2ray-http-upgrade 等价（官方示例）。
                p.put("network", "ws");
                Map<String, Object> opts = new LinkedHashMap<>();
                opts.put("path", transport.optString("path", "/"));
                opts.put("v2ray-http-upgrade", true);
                String host = transport.optString("host");
                if (!host.isEmpty()) {
                    Map<String, Object> h = new LinkedHashMap<>();
                    h.put("Host", host);
                    opts.put("headers", h);
                }
                p.put("ws-opts", opts);
            } else if ("grpc".equals(tt)) {
                p.put("network", "grpc");
                Map<String, Object> opts = new LinkedHashMap<>();
                opts.put("grpc-service-name",
                        transport.optString("service_name"));
                p.put("grpc-opts", opts);
            } else if ("http".equals(tt)) {
                p.put("network", "h2");
            }
        }
        JSONObject mux = o.optJSONObject("multiplex");
        if (mux != null && mux.optBoolean("enabled")) {
            // mihomo smux 是映射不是布尔（旧版 true 解析
            // 丢弃/报错，多路复用节点出站参数不全）。
            Map<String, Object> smux = new LinkedHashMap<>();
            smux.put("enabled", true);
            String proto = mux.optString("protocol", "smux");
            smux.put("protocol", proto.isEmpty()
                    ? "smux" : proto);
            if (mux.optInt("max_connections") > 0) {
                smux.put("max-connections",
                        mux.optInt("max_connections"));
            }
            if (mux.optInt("min_streams") > 0) {
                smux.put("min-streams",
                        mux.optInt("min_streams"));
            }
            if (mux.optInt("max_streams") > 0) {
                smux.put("max-streams",
                        mux.optInt("max_streams"));
            }
            if (mux.optBoolean("padding")) {
                smux.put("padding", true);
            }
            p.put("smux", smux);
        }
        String detour = o.optString("detour");
        if (!detour.isEmpty()) p.put("dialer-proxy", detour);
        return p;
    }

    private static void emitMap(StringBuilder y,
                                Map<String, Object> map, int indent,
                                boolean listItem) {
        boolean first = true;
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if (listItem && first) {
                y.append(spaces(indent - 2)).append("- ");
            } else {
                y.append(spaces(indent));
            }
            first = false;
            y.append(e.getKey()).append(':');
            Object v = e.getValue();
            if (v instanceof Map) {
                y.append('\n');
                @SuppressWarnings("unchecked")
                Map<String, Object> sub = (Map<String, Object>) v;
                emitMap(y, sub, indent + 2, false);
            } else if (v instanceof List) {
                y.append('\n');
                for (Object item : (List<?>) v) {
                    y.append(spaces(indent + 2)).append("- ")
                            .append(q(String.valueOf(item)))
                            .append('\n');
                }
            } else if (v instanceof Number
                    || v instanceof Boolean) {
                y.append(' ').append(v).append('\n');
            } else {
                y.append(' ').append(q(String.valueOf(v)))
                        .append('\n');
            }
        }
    }

    private static String spaces(int n) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < n; i++) s.append(' ');
        return s.toString();
    }

    static String q(String s) {
        if (s == null) s = "";
        return "'" + s.replace("'", "''") + "'";
    }
}
