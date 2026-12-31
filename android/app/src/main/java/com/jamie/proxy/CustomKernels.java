package com.jamie.proxy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 自定义内核包 .pkpack 导入/存储/删除（第三期）。
 *
 * 包格式（zip）：kernel.json 清单必需，classes.dex 与
 * lib/arm64-v8a/*.so 至少其一。清单字段：name/version/
 * engine/baseEngine/arch/configFormat/capabilities/
 * minShellVersion/sha256（可选，包内文件哈希表）。
 *
 * 安全边界说实话：导入=执行第三方代码、能看全部流量，
 * UI 导入前强提示二次确认；本类只做校验与落盘，
 * dex/so 只在 :kernel 进程按 baseEngine 路由时才可能
 * 被加载，校验不过整包拒绝不留半成品。
 * 当前 baseEngine 只认 sing-box/mihomo（真切换到对应
 * 内置引擎）；concord 构建待批准，声明 concord 的包
 * 校验通过入库但胶囊不可选并注明，不假事件。
 */
final class CustomKernels {
    private CustomKernels() {}

    static final long MAX_PACK_BYTES = 120L * 1024 * 1024;
    static final long MAX_ENTRY_BYTES = 120L * 1024 * 1024;
    static final int MAX_ENTRIES = 512;

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "kernels");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File registryFile(Context c) {
        return new File(dir(c), "registry.json");
    }

    /** 已导入自定义内核清单（注册表文件一处管理）。 */
    static synchronized List<JSONObject> list(Context c) {
        List<JSONObject> out = new ArrayList<>();
        File f = registryFile(c);
        if (!f.exists()) return out;
        try (InputStream in = new FileInputStream(f)) {
            String text = new String(in.readAllBytes(),
                    StandardCharsets.UTF_8);
            JSONArray arr = new JSONArray(text);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && !o.optString("id").isEmpty()) {
                    out.add(o);
                }
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private static synchronized void saveRegistry(Context c,
            List<JSONObject> items) throws Exception {
        JSONArray arr = new JSONArray();
        for (JSONObject o : items) arr.put(o);
        File tmp = new File(dir(c), "registry.json.tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) {
            os.write(arr.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(registryFile(c))) {
            throw new Exception("registry write failed");
        }
    }

    static JSONObject find(Context c, String id) {
        for (JSONObject o : list(c)) {
            if (id != null && id.equals(o.optString("id"))) return o;
        }
        return null;
    }

    /** 导入校验并入库。返回注册表条目，失败抛错整包拒绝。 */
    static synchronized JSONObject importPack(Context c,
            InputStream raw) throws Exception {
        byte[] pack = readBounded(raw, MAX_PACK_BYTES);
        Map<String, byte[]> entries = unzipBounded(pack);
        byte[] manifestBytes = entries.get("kernel.json");
        if (manifestBytes == null) {
            throw new Exception("缺少 kernel.json 清单");
        }
        JSONObject m = new JSONObject(new String(manifestBytes,
                StandardCharsets.UTF_8));
        String name = m.optString("name").trim();
        String version = m.optString("version").trim();
        String engine = m.optString("engine").trim();
        String base = m.optString("baseEngine", engine).trim();
        String arch = m.optString("arch", "arm64-v8a").trim();
        String format = m.optString("configFormat").trim();
        if (name.isEmpty() || version.isEmpty()) {
            throw new Exception("清单缺 name/version");
        }
        if (!"arm64-v8a".equals(arch)) {
            throw new Exception("架构不符：" + arch);
        }
        if (!Kernels.SING_BOX.equals(base)
                && !Kernels.MIHOMO.equals(base)
                && !Kernels.CONCORD.equals(base)) {
            throw new Exception("未知 baseEngine：" + base);
        }
        if (format.isEmpty()) {
            format = Kernels.SING_BOX.equals(base)
                    ? "singboxJson" : "clashYaml";
        }
        boolean hasDex = entries.containsKey("classes.dex");
        boolean hasSo = false;
        for (String k : entries.keySet()) {
            if (k.startsWith("lib/arm64-v8a/")
                    && k.endsWith(".so")) hasSo = true;
        }
        if (!hasDex && !hasSo) {
            throw new Exception("包内无 classes.dex 也无 .so");
        }
        // 清单 sha256 哈希表（可选）：声明了就逐个验
        JSONObject hashes = m.optJSONObject("sha256");
        if (hashes != null) {
            java.util.Iterator<String> keys = hashes.keys();
            while (keys.hasNext()) {
                String path = keys.next();
                byte[] data = entries.get(path);
                if (data == null) {
                    throw new Exception("哈希声明文件缺失：" + path);
                }
                String want = hashes.optString(path)
                        .toLowerCase(java.util.Locale.US);
                if (!sha256Hex(data).equals(want)) {
                    throw new Exception("哈希不符：" + path);
                }
            }
        }
        String packHash = sha256Hex(pack);
        String id = "custom-" + packHash.substring(0, 12);
        File dest = new File(dir(c), id);
        deleteTree(dest);
        if (!dest.mkdirs()) throw new Exception("建目录失败");
        try {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                File out = new File(dest, e.getKey());
                String canon = out.getCanonicalPath();
                if (!canon.startsWith(
                        dest.getCanonicalPath() + File.separator)) {
                    throw new Exception("非法路径：" + e.getKey());
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                try (FileOutputStream os =
                        new FileOutputStream(out)) {
                    os.write(e.getValue());
                }
                // Android 14+ 动态加载 dex/so 需只读
                out.setReadOnly();
            }
        } catch (Exception e) {
            deleteTree(dest);
            throw e;
        }
        JSONObject item = new JSONObject();
        item.put("id", id);
        item.put("name", name);
        item.put("version", version);
        item.put("engine", engine.isEmpty() ? base : engine);
        item.put("baseEngine", base);
        item.put("format", format);
        item.put("sha256", packHash);
        item.put("author", m.optString("author"));
        JSONArray caps = m.optJSONArray("capabilities");
        item.put("capabilities", caps == null
                ? new JSONArray() : caps);
        List<JSONObject> items = list(c);
        items.removeIf(o -> id.equals(o.optString("id")));
        items.add(item);
        saveRegistry(c, items);
        return item;
    }

    /** 多选删除：删目录+注册表。返回删除数。 */
    static synchronized int delete(Context c, List<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        List<JSONObject> items = list(c);
        int removed = 0;
        List<JSONObject> keep = new ArrayList<>();
        for (JSONObject o : items) {
            if (ids.contains(o.optString("id"))) {
                deleteTree(new File(dir(c), o.optString("id")));
                removed++;
            } else {
                keep.add(o);
            }
        }
        try {
            saveRegistry(c, keep);
        } catch (Throwable ignored) { }
        return removed;
    }

    /** 一键重置清自定义：目录整删（注册表随之消失）。 */
    static synchronized void clearAll(Context c) {
        deleteTree(dir(c));
        dir(c);
    }

    private static byte[] readBounded(InputStream in, long max)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        long total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) throw new Exception("内核包过大");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static Map<String, byte[]> unzipBounded(byte[] pack)
            throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zin = new ZipInputStream(
                new java.io.ByteArrayInputStream(pack))) {
            ZipEntry e;
            int count = 0;
            while ((e = zin.getNextEntry()) != null) {
                if (++count > MAX_ENTRIES) {
                    throw new Exception("包内文件过多");
                }
                String name = e.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("../")
                        || name.equals("..")) {
                    throw new Exception("非法路径：" + name);
                }
                if (e.isDirectory()) continue;
                entries.put(name,
                        readBounded(zin, MAX_ENTRY_BYTES));
            }
        }
        if (entries.isEmpty()) throw new Exception("不是有效的内核包");
        return entries;
    }

    static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format(
                java.util.Locale.US, "%02x", b));
        return sb.toString();
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.setWritable(true);
        f.delete();
    }
}
