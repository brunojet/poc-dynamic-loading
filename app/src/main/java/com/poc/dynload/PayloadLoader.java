package com.poc.dynload;

import android.content.Context;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import dalvik.system.DexClassLoader;

/**
 * O coração da PoC: baixa código que não estava no classes.dex do APK,
 * decripta, extrai e EXECUTA. O APK é só uma CASCA assinada — vitrine vazia.
 *
 * TRÊS CAMADAS na CDN:
 *   catalog.json  -> lista de jogos (nome + URL do manifesto de cada um)
 *   <jogo>.json   -> manifesto do jogo: entry/lib/data + payload + sha256
 *   payload.enc   -> ZIP encriptado: glue.jar (dex) + libNNN-<abi>.so
 *
 * Fluxo: a casca baixa o catálogo, monta o menu, a pessoa escolhe; aí baixa
 * o manifesto daquele jogo e SÓ os artefatos cujo sha256 mudou (o hash do
 * arquivo em cache é a chave; serve também de verificação de integridade),
 * decripta, carrega o dex e instancia a classe "entry" (que implementa
 * GamePayload). Trocar de jogo baixa só o payload novo; o que repete, não.
 *
 * Variante "embed" (BuildConfig.EMBEDDED_SO): a .so vem assinada DENTRO do
 * APK (caso do POS Positivo, que bloqueia .so externa mas não o dex); então
 * baixa só o glue (payload.glue) e usa a .so do APK. As demais baixam o
 * payload completo (payload.full), com a .so junto.
 *
 * Chave/IV abaixo são só ofuscação de demo — não é segurança de verdade,
 * e esse é justamente o ponto: o APK passou limpo na assinatura.
 */
public final class PayloadLoader {

    // Catálogo: a lista de jogos. Mesma URL para todas as variantes.
    private static final String CATALOG_URL =
            "https://cdn.brunojet.com.br/doom/catalog.json";

    /** Feedback de progresso p/ a UI (fases e bytes baixados). */
    public interface Progress {
        void onPhase(String msg);
        void onBytes(long read, long total);
    }

    /** Uma entrada do catálogo (um jogo que a casca pode carregar). */
    public static final class GameEntry {
        public final String id;
        public final String name;
        public final boolean available;
        public final String manifestUrl;
        GameEntry(String id, String name, boolean available, String manifestUrl) {
            this.id = id; this.name = name;
            this.available = available; this.manifestUrl = manifestUrl;
        }
    }

    // AES-256-CBC, sem salt (combina com `openssl enc -nosalt -K .. -iv ..`)
    private static final byte[] KEY = hex(
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
    private static final byte[] IV = hex("0f0e0d0c0b0a09080706050403020100");

    private PayloadLoader() {}

    /** Baixa o catálogo e devolve a lista de jogos (chamar FORA da UI thread). */
    public static List<GameEntry> fetchCatalog() throws Exception {
        JSONObject cat = new JSONObject(new String(download(CATALOG_URL, null), "UTF-8"));
        JSONArray games = cat.getJSONArray("games");
        List<GameEntry> out = new ArrayList<>(games.length());
        for (int i = 0; i < games.length(); i++) {
            JSONObject g = games.getJSONObject(i);
            out.add(new GameEntry(
                    g.getString("id"),
                    g.getString("name"),
                    g.optBoolean("available", true),
                    g.getString("manifest")));
        }
        return out;
    }

    /** Carrega um jogo do catálogo (chamar FORA da UI thread). */
    public static GamePayload load(Context ctx, GameEntry game, Progress p) throws Exception {
        File work = new File(ctx.getCodeCacheDir(), "payload");
        deleteDir(work);
        work.mkdirs();

        // 0) MANIFESTO do jogo: diz como carregar (entry/lib/data), qual payload
        //    usar e o sha256 esperado de cada artefato (fonte da verdade).
        phase(p, "Consultando manifesto…");
        JSONObject manifest = new JSONObject(
                new String(download(game.manifestUrl, null), "UTF-8"));
        JSONObject arts = manifest.getJSONObject("artifacts");
        String entry = manifest.getString("entry"); // classe que implementa GamePayload
        String lib   = manifest.getString("lib");   // nome base da .so (lib<lib>.so)
        String data  = manifest.getString("data");  // arquivo de dados (ex.: doom1.wad)
        JSONObject payloads = manifest.getJSONObject("payload");
        // embed: só o glue (a .so vem do APK); demais: payload completo (glue + .so)
        String payloadKey = BuildConfig.EMBEDDED_SO
                ? payloads.getString("glue")
                : payloads.getString("full");

        // 1) payload (motor + glue, ou só o glue na embed): baixa só se o hash
        //    do cache não bater com o manifesto; confere o sha256 do que veio.
        File encCache = new File(ctx.getCacheDir(), payloadKey);
        ensure(arts, payloadKey, encCache, p, "motor");

        // 2) dados do jogo (WAD/PAK/GRP) -> filesDir/<data>. O glue acha o
        //    arquivo AQUI (pelo nome que ele conhece) e NÃO toca em assets.
        File dataFile = new File(ctx.getFilesDir(), data);
        ensure(arts, data, dataFile, p, "dados");

        // 3) decripta e extrai o payload
        phase(p, "Descriptografando…");
        byte[] zip = decrypt(readFile(encCache));
        unzip(zip, work);

        // 4) de onde vem a lib<lib>.so que o glue vai carregar:
        //    - cdn*: veio NO payload; escolhe a ABI e deixa como lib<lib>.so no
        //      work dir, que vira o librarySearchPath.
        //    - embed: já está DENTRO do APK (nativeLibraryDir), assinada.
        String libSearchPath;
        if (BuildConfig.EMBEDDED_SO) {
            libSearchPath = ctx.getApplicationInfo().nativeLibraryDir;
        } else {
            String abi = Build.SUPPORTED_ABIS[0];
            File soSrc = new File(work, "lib" + lib + "-" + abi + ".so");
            if (!soSrc.exists()) {
                throw new IOException("Sem .so (" + lib + ") para a ABI " + abi
                        + " (SUPPORTED_ABIS=" + java.util.Arrays.toString(Build.SUPPORTED_ABIS) + ")");
            }
            File soDst = new File(work, "lib" + lib + ".so");
            soDst.delete();
            soSrc.renameTo(soDst);
            libSearchPath = work.getAbsolutePath();
        }
        // De propósito NÃO carregamos a .so aqui. A lib e a classe nativa
        // precisam estar no MESMO classloader, senão os métodos nativos não
        // resolvem (UnsatisfiedLinkError). O librarySearchPath do DexClassLoader
        // aponta pra .so e o próprio payload faz System.loadLibrary.

        // 5) carrega o dex (glue.jar) e instancia a classe "entry" por reflexão
        File jar = new File(work, "glue.jar");
        // Android 10+ recusa carregar um dex GRAVÁVEL (SecurityException:
        // "Writable dex file ... is not allowed"). "Bypass" documentado e
        // trivial: marcar como somente-leitura. A trava existe, mas não segura.
        jar.setReadOnly();
        DexClassLoader dcl = new DexClassLoader(
                jar.getAbsolutePath(),
                work.getAbsolutePath(),   // optimizedDir (ignorado em ART recente)
                libSearchPath,            // acha lib<lib>.so (payload ou APK)
                ctx.getClassLoader());    // pai = app, pra achar android.* e GamePayload

        Class<?> cls = dcl.loadClass(entry);
        Object instance = cls.getConstructor(Context.class).newInstance(ctx);
        return (GamePayload) instance;
    }

    // ---------------- helpers ----------------

    /**
     * Garante que {@code dest} tenha o conteúdo que o manifesto manda para
     * {@code name}. O hash do arquivo em cache é a chave: bate -> não baixa;
     * difere ou sumiu -> baixa só esse artefato, confere o sha256 e grava.
     */
    private static void ensure(JSONObject arts, String name, File dest,
                               Progress p, String label) throws Exception {
        JSONObject a = arts.getJSONObject(name);
        String want = a.getString("sha256");
        String url = a.getString("url");

        if (dest.exists() && dest.length() > 0 && want.equalsIgnoreCase(sha256(dest))) {
            phase(p, label + " em cache (inalterado)");
            return;
        }

        phase(p, "Baixando " + label + " da CDN…");
        byte[] data = download(url, p);
        String got = sha256(data);
        if (!want.equalsIgnoreCase(got)) {
            throw new IOException("Hash do " + label + " não confere — esperado "
                    + want + ", veio " + got);
        }
        writeAll(dest, data);
    }

    private static byte[] decrypt(byte[] in) throws Exception {
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(KEY, "AES"), new IvParameterSpec(IV));
        return c.doFinal(in);
    }

    // Baixa da CDN por HTTPS, reportando bytes. É chamado FORA da UI thread
    // (MenuActivity faz o load num Thread) — senão: NetworkOnMainThreadException.
    private static byte[] download(String urlStr, Progress p) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("Accept", "application/octet-stream");
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("CDN HTTP " + code + " em " + urlStr);
            }
            long total = conn.getContentLengthLong();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(
                    total > 0 ? (int) total : 1 << 20);
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[1 << 16];
                long read = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    read += n;
                    if (p != null) p.onBytes(read, total);
                }
            }
            return bos.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    private static void phase(Progress p, String msg) {
        if (p != null) p.onPhase(msg);
    }

    private static String sha256(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return hexOf(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String sha256(byte[] data) throws IOException {
        try {
            return hexOf(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static String hexOf(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xf, 16));
            sb.append(Character.forDigit(x & 0xf, 16));
        }
        return sb.toString();
    }

    private static byte[] readFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }

    private static void writeAll(File f, byte[] data) throws IOException {
        try (OutputStream os = new FileOutputStream(f)) {
            os.write(data);
        }
    }

    private static void unzip(byte[] zipBytes, File dir) throws IOException {
        try (ZipInputStream zis = new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            byte[] buf = new byte[1 << 16];
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                File out = new File(dir, new File(e.getName()).getName()); // achata caminho
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) os.write(buf, 0, n);
                }
            }
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static void deleteDir(File d) {
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) { if (f.isDirectory()) deleteDir(f); f.delete(); }
    }

    private static byte[] hex(String s) {
        int n = s.length() / 2;
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++)
            b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
}
