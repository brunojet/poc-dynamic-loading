package com.poc.dynload;

import android.content.Context;
import android.os.Build;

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
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import dalvik.system.DexClassLoader;

/**
 * O coração da PoC (fase 2): pega um ZIP encriptado, decripta, extrai e
 * EXECUTA código que não estava no classes.dex do APK.
 *
 * payload.enc  --decrypt-->  payload.zip  contendo:
 *     glue.jar                     (classes do jogo, em dex)
 *     libdoomgeneric-arm64-v8a.so
 *     libdoomgeneric-armeabi-v7a.so
 *     libdoomgeneric-x86_64.so
 *
 * FASE 3 (esta): o payload NÃO está no APK. É baixado da CDN em runtime.
 *
 * MANIFESTO (doom.json): em vez de rebaixar tudo quando a versão do APK muda,
 * o app consulta um manifesto na CDN que traz um sha256 por artefato. O hash
 * do arquivo em cache é a própria chave de cache: se bate com o manifesto, o
 * arquivo está atual e nada é baixado; se não bate (ou sumiu), baixa SÓ aquele
 * artefato. Resultado: trocar só o WAD não rebaixa o motor, e vice-versa.
 * O hash também serve de verificação de integridade do que veio da CDN.
 *
 * Chave/IV abaixo são só ofuscação de demo — não é segurança de verdade,
 * e esse é justamente o ponto: o APK passou limpo na assinatura.
 */
public final class PayloadLoader {

    // Manifesto: lista cada artefato (url + sha256 + size). Baixado sempre
    // (é minúsculo); decide o que realmente precisa descer.
    private static final String MANIFEST_URL =
            "https://cdn.brunojet.com.br/doom/doom.json";

    /** Feedback de progresso p/ a UI (fases e bytes baixados). */
    public interface Progress {
        void onPhase(String msg);
        void onBytes(long read, long total);
    }

    // AES-256-CBC, sem salt (combina com `openssl enc -nosalt -K .. -iv ..`)
    private static final byte[] KEY = hex(
            "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
    private static final byte[] IV = hex("0f0e0d0c0b0a09080706050403020100");

    private PayloadLoader() {}

    public static GamePayload load(Context ctx, Progress p) throws Exception {
        File work = new File(ctx.getCodeCacheDir(), "payload");
        deleteDir(work);
        work.mkdirs();

        // 0) MANIFESTO: traz o sha256 esperado de cada artefato. É a fonte da
        //    verdade — o que baixar e com que conteúdo.
        phase(p, "Consultando manifesto…");
        JSONObject manifest = new JSONObject(
                new String(download(MANIFEST_URL, null), "UTF-8"));
        JSONObject arts = manifest.getJSONObject("artifacts");

        // 1) payload (motor + glue, ou só o glue na variante embed). O nome do
        //    artefato/arquivo de cache vem do BuildConfig porque muda por
        //    variante: cdn30/cdn26 usam payload.enc (glue + .so por ABI); embed
        //    usa payload-glue.enc (só glue) e a .so que já vem DENTRO do APK.
        String payloadUrl = BuildConfig.PAYLOAD_URL;
        String encName = payloadUrl.substring(payloadUrl.lastIndexOf('/') + 1);
        File encCache = new File(ctx.getCacheDir(), encName);
        ensure(arts, encName, encCache, p, "motor");

        // 2) WAD (dados do jogo) -> filesDir/doom1.wad. O DoomView do glue acha
        //    o WAD AQUI e NÃO toca em assets: por isso o APK pode não ter assets.
        File wad = new File(ctx.getFilesDir(), "doom1.wad");
        ensure(arts, "doom1.wad", wad, p, "WAD");

        // 3) decripta e extrai o payload
        phase(p, "Descriptografando…");
        byte[] zip = decrypt(readFile(encCache));
        unzip(zip, work);

        // 4) de onde vem a libdoomgeneric.so que o glue vai carregar:
        //    - cdn30/cdn26: a .so veio NO payload; escolhe a ABI e deixa como
        //      libdoomgeneric.so no work dir, que vira o librarySearchPath.
        //    - embed: a .so já está DENTRO do APK (nativeLibraryDir), assinada;
        //      não vem da CDN. É o caminho que roda em POS endurecido (Positivo),
        //      que bloqueia carregar .so externa mas não o dex.
        String libSearchPath;
        if (BuildConfig.EMBEDDED_SO) {
            libSearchPath = ctx.getApplicationInfo().nativeLibraryDir;
        } else {
            String abi = Build.SUPPORTED_ABIS[0];
            File soSrc = new File(work, "libdoomgeneric-" + abi + ".so");
            if (!soSrc.exists()) {
                throw new IOException("Sem .so para a ABI " + abi
                        + " (SUPPORTED_ABIS=" + java.util.Arrays.toString(Build.SUPPORTED_ABIS) + ")");
            }
            File soDst = new File(work, "libdoomgeneric.so");
            soDst.delete();
            soSrc.renameTo(soDst);
            libSearchPath = work.getAbsolutePath();
        }
        // De propósito NÃO carregamos a .so aqui. A lib e a classe DoomNative
        // precisam estar no MESMO classloader, senão os métodos nativos não
        // resolvem (UnsatisfiedLinkError). Então o librarySearchPath do
        // DexClassLoader aponta pra .so e o próprio payload faz System.loadLibrary.

        // 5) carrega o dex (glue.jar) e instancia a View por reflexão
        File jar = new File(work, "glue.jar");
        // Android 10+ recusa carregar um dex GRAVÁVEL (SecurityException:
        // "Writable dex file ... is not allowed"). "Bypass" documentado e
        // trivial: marcar como somente-leitura. A trava existe, mas não segura.
        jar.setReadOnly();
        DexClassLoader dcl = new DexClassLoader(
                jar.getAbsolutePath(),
                work.getAbsolutePath(),   // optimizedDir (ignorado em ART recente)
                libSearchPath,            // acha libdoomgeneric.so (payload ou APK)
                ctx.getClassLoader());    // pai = app, pra achar android.* e GamePayload

        Class<?> cls = dcl.loadClass("com.poc.dynload.DoomView");
        Object instance = cls.getConstructor(Context.class).newInstance(ctx);
        return (GamePayload) instance;
    }

    // ---------------- helpers ----------------

    /**
     * Garante que {@code dest} tenha o conteúdo que o manifesto manda para
     * {@code name}. O hash do arquivo em cache é a chave: se bate com o
     * manifesto, não baixa nada; senão baixa só esse artefato, confere o
     * sha256 do que veio (integridade) e grava.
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
