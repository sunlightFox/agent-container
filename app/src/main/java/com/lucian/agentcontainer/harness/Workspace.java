package com.lucian.agentcontainer.harness;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Agent 工作区（宿主私有沙盒目录）：文件读写带路径越界防护与大小上限。纯文件逻辑，JVM 可测。 */
public final class Workspace {
    public static final long MAX_FILE = 1024 * 1024;
    private final File root;

    public Workspace(File root) { this.root = root; root.mkdirs(); }
    public File root() { return root; }

    public File resolve(String rel) throws Exception {
        String p = rel == null ? "" : rel.trim();
        if (p.startsWith("/")) p = p.substring(1);
        File base = root.getCanonicalFile();
        File f = new File(base, p.isEmpty() ? "." : p).getCanonicalFile();
        if (!f.getPath().equals(base.getPath()) && !f.getPath().startsWith(base.getPath() + File.separator))
            throw new IllegalArgumentException("路径越界，拒绝：" + rel);
        return f;
    }

    public String list(String rel) {
        try {
            File dir = resolve(rel == null || rel.isEmpty() ? "." : rel);
            if (!dir.exists()) return "失败：目录不存在 " + rel;
            if (dir.isFile()) return "[文件] " + rel + "  " + dir.length() + " B";
            File[] kids = dir.listFiles();
            if (kids == null || kids.length == 0) return "（工作区" + (rel == null || rel.isEmpty() ? "" : " " + rel) + " 为空）";
            Arrays.sort(kids, (a, b) -> a.isDirectory() != b.isDirectory() ? (a.isDirectory() ? -1 : 1) : a.getName().compareTo(b.getName()));
            StringBuilder sb = new StringBuilder();
            for (File k : kids) {
                sb.append(k.isDirectory() ? "[目录] " : "[文件] ").append(k.getName());
                if (k.isFile()) sb.append("  ").append(k.length()).append(" B");
                sb.append('\n');
            }
            return sb.toString().trim();
        } catch (Exception e) { return "失败：" + e.getMessage(); }
    }

    public List<String> listNames(String rel) {
        List<String> out = new ArrayList<>();
        try {
            File dir = resolve(rel == null || rel.isEmpty() ? "." : rel);
            File[] kids = dir.listFiles();
            if (kids != null) for (File k : kids) out.add(k.getName() + (k.isDirectory() ? "/" : ""));
        } catch (Exception ignored) {}
        return out;
    }

    public String read(String rel) {
        try {
            File f = resolve(rel);
            if (!f.isFile()) return "失败：文件不存在 " + rel;
            if (f.length() > MAX_FILE) return "失败：文件过大（" + f.length() + " B），上限 1MB";
            byte[] data = Files.readAllBytes(f.toPath());
            for (byte b : data) if (b == 0) return "（二进制文件 " + f.length() + " B，不以文本返回）";
            return new String(data, StandardCharsets.UTF_8);
        } catch (Exception e) { return "失败：" + e.getMessage(); }
    }

    public String write(String rel, String content, boolean append) {
        try {
            File f = resolve(rel);
            if (f.getPath().equals(root.getCanonicalPath())) return "失败：路径为空";
            if (content != null && content.getBytes(StandardCharsets.UTF_8).length > MAX_FILE)
                return "失败：内容过大，上限 1MB";
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            if (append && f.exists()) {
                String old = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                content = old + (content == null ? "" : content);
            }
            Files.write(f.toPath(), (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            return "已写入工作区 " + rel + "（" + f.length() + " B）";
        } catch (Exception e) { return "失败：" + e.getMessage(); }
    }

    public String delete(String rel) {
        try {
            File f = resolve(rel);
            if (f.getPath().equals(root.getCanonicalPath())) return "失败：不能删除工作区根目录";
            if (!f.exists()) return "失败：不存在 " + rel;
            deleteRec(f);
            return "已删除工作区 " + rel;
        } catch (Exception e) { return "失败：" + e.getMessage(); }
    }

    private void deleteRec(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRec(k);
        f.delete();
    }
}
