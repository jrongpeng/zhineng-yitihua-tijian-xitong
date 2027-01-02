package com.hms.admin.service.sign;

import com.hms.service.v2.SysParamService;
import com.itextpdf.kernel.pdf.PdfDocument;
import com.itextpdf.kernel.pdf.PdfReader;
import com.itextpdf.kernel.pdf.StampingProperties;
import com.itextpdf.signatures.BouncyCastleDigest;
import com.itextpdf.signatures.DigestAlgorithms;
import com.itextpdf.signatures.PdfPKCS7;
import com.itextpdf.signatures.PdfSignatureAppearance;
import com.itextpdf.signatures.PdfSigner;
import com.itextpdf.signatures.PrivateKeySignature;
import com.itextpdf.signatures.SignatureUtil;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 电子签名服务：按参数 {@code sign.mode} 决定签名方式。
 *
 * <ul>
 *   <li>RSA：RSA-2048 + SHA-256，iText PdfSigner 做 PDF 数字签名（默认）。首次使用时若密钥库不存在，
 *       自动生成自签证书并落盘（PKCS#12），保证「开箱即签」；正式上线可替换为 CA 签发证书。</li>
 *   <li>GM：国密 SM2/SM3，需要导入国密证书与私钥；未配置时明确返回「未就绪」，不伪造签名。</li>
 *   <li>THIRD：第三方签章服务商，需要服务商接口账号；未配置时返回「未就绪」。</li>
 * </ul>
 *
 * <p>密钥库默认 {@code <user.dir>/_sign/hms-sign.p12}，密码默认 {@code hms@sign}，
 * 可用 JVM 参数 {@code -Dhms.sign.keystore} / {@code -Dhms.sign.password} 覆盖。</p>
 */
@Service
public class SignService {

    private static final Logger log = LoggerFactory.getLogger(SignService.class);

    private static final String DEFAULT_ALIAS = "hms-report";
    private static final String DEFAULT_PWD = "hms@sign";
    private static final String DEFAULT_DIR = "_sign";
    private static final String DEFAULT_FILE = "hms-sign.p12";

    private final SysParamService paramService;
    /** 证书链与私钥缓存，避免每次签名都读盘。 */
    private volatile PrivateKey privateKey;
    private volatile Certificate[] chain;
    private volatile String cachedAlias;

    public SignService(SysParamService paramService) {
        this.paramService = paramService;
        if (Security.getProvider("BC") == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    /** 当前签名模式：GM / RSA / THIRD。 */
    public String mode() {
        String m = paramService.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SIGN_MODE);
        return m == null || m.isBlank() ? SysParamService.DEFAULT_SIGN_MODE : m.trim();
    }

    /** 证书别名：参数优先，空则用默认别名。 */
    public String alias() {
        String a = paramService.get(SysParamService.DEFAULT_INSTITUTION_ID, SysParamService.KEY_SIGN_CERT_ALIAS);
        return a == null || a.isBlank() ? DEFAULT_ALIAS : a.trim();
    }

    /** 密钥库与密码（JVM 参数可覆盖）。 */
    private File keystoreFile() {
        String path = System.getProperty("hms.sign.keystore");
        if (path != null && !path.isBlank()) return new File(path);
        return new File(new File(System.getProperty("user.dir", "."), DEFAULT_DIR), DEFAULT_FILE);
    }

    private String keystorePassword() {
        String p = System.getProperty("hms.sign.password");
        return p == null || p.isBlank() ? DEFAULT_PWD : p;
    }

    /**
     * 对 PDF 做数字签名。
     *
     * @param pdf 原始 PDF 字节
     * @return 签名结果：ok / mode / 说明；失败时 message 给出原因
     */
    public Map<String, Object> signPdf(byte[] pdf) {
        Map<String, Object> out = new LinkedHashMap<>();
        String mode = mode();
        out.put("mode", mode);
        if (!"RSA".equals(mode)) {
            out.put("ok", false);
            out.put("ready", false);
            out.put("message", "GM".equals(mode)
                    ? "国密签名需导入 SM2 证书与私钥后再启用（sign.mode=GM 已选但未配置证书）"
                    : "第三方签章需配置服务商接口账号后再启用（sign.mode=THIRD）");
            return out;
        }
        try {
            ensureKeyMaterial();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            PdfReader reader = new PdfReader(new ByteArrayInputStream(pdf));
            PdfSigner signer = new PdfSigner(reader, baos, new StampingProperties().useAppendMode());
            PdfSignatureAppearance appearance = signer.getSignatureAppearance();
            appearance.setReason("体检报告数字签名");
            appearance.setLocation("HMS");
            signer.setFieldName("HMS_SIGN_" + System.currentTimeMillis());
            signer.signDetached(new BouncyCastleDigest(),
                    new PrivateKeySignature(privateKey, DigestAlgorithms.SHA256, "BC"),
                    chain, null, null, null, 0, PdfSigner.CryptoStandard.CADES);
            out.put("ok", true);
            out.put("ready", true);
            out.put("pdf", baos.toByteArray());
            out.put("alias", cachedAlias);
            out.put("message", "已用 RSA-2048 + SHA-256 完成 PDF 数字签名");
            return out;
        } catch (Exception e) {
            log.warn("[SIGN] PDF 签名失败: {}", e.getMessage());
            out.put("ok", false);
            out.put("ready", true);
            out.put("message", "签名失败：" + e.getMessage());
            return out;
        }
    }

    /** 验签：返回每个签名域的算法、签署者与完整性结果。 */
    public Map<String, Object> verify(byte[] pdf) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> list = new ArrayList<>();
        try (PdfDocument doc = new PdfDocument(new PdfReader(new ByteArrayInputStream(pdf)))) {
            SignatureUtil su = new SignatureUtil(doc);
            List<String> names = su.getSignatureNames();
            for (String name : names) {
                Map<String, Object> m = new LinkedHashMap<>();
                PdfPKCS7 pk = su.readSignatureData(name);
                m.put("field", name);
                m.put("signDate", pk.getSignDate() == null ? "" : pk.getSignDate().getTime());
                m.put("algorithm", pk.getDigestAlgorithm());
                m.put("signer", pk.getSigningCertificate() == null ? "" : pk.getSigningCertificate().getSubjectX500Principal().getName());
                boolean ok;
                try {
                    ok = pk.verifySignatureIntegrityAndAuthenticity();
                } catch (Exception e) {
                    ok = false;
                    m.put("error", e.getMessage());
                }
                m.put("ok", ok);
                list.add(m);
            }
        } catch (Exception e) {
            out.put("ok", false);
            out.put("message", "验签失败：" + e.getMessage());
            return out;
        }
        out.put("ok", !list.isEmpty() && list.stream().allMatch(m -> Boolean.TRUE.equals(m.get("ok"))));
        out.put("count", list.size());
        out.put("signatures", list);
        return out;
    }

    /** 证书信息（供接入中心显示就绪情况）。 */
    public Map<String, Object> certInfo() {
        Map<String, Object> out = new LinkedHashMap<>();
        String alias = alias();
        File f = keystoreFile();
        out.put("keystore", f.getAbsolutePath());
        out.put("alias", alias);
        try {
            ensureKeyMaterial();
            out.put("exists", f.exists());
            X509Certificate x = (X509Certificate) chain[0];
            out.put("subject", x.getSubjectX500Principal().getName());
            out.put("issuer", x.getIssuerX500Principal().getName());
            out.put("notBefore", x.getNotBefore().getTime());
            out.put("notAfter", x.getNotAfter().getTime());
            out.put("selfSigned", x.getSubjectX500Principal().equals(x.getIssuerX500Principal()));
            out.put("ready", true);
        } catch (Exception e) {
            out.put("ready", false);
            out.put("message", e.getMessage());
        }
        return out;
    }

    /** 首次使用时生成自签证书（RSA-2048，10 年有效），已有则直接加载。 */
    private synchronized void ensureKeyMaterial() throws Exception {
        String alias = alias();
        if (privateKey != null && alias.equals(cachedAlias)) return;
        File f = keystoreFile();
        String pwd = keystorePassword();
        KeyStore ks;
        if (f.exists()) {
            ks = KeyStore.getInstance("PKCS12");
            try (FileInputStream in = new FileInputStream(f)) {
                ks.load(in, pwd.toCharArray());
            }
        } else {
            File dir = f.getParentFile();
            if (dir != null && !dir.exists() && !dir.mkdirs()) throw new IllegalStateException("无法创建密钥库目录：" + dir);
            ks = KeyStore.getInstance("PKCS12");
            ks.load(null, null);
            java.security.KeyPairGenerator kpg = java.security.KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            java.security.KeyPair kp = kpg.generateKeyPair();
            X500Name dn = new X500Name("CN=HMS Report Signing, O=Smart Health Check, C=CN");
            long now = System.currentTimeMillis();
            ContentSigner cs = new JcaContentSignerBuilder("SHA256withRSA").setProvider("BC").build(kp.getPrivate());
            X509Certificate cert = new JcaX509CertificateConverter().setProvider("BC").getCertificate(
                    new JcaX509v3CertificateBuilder(dn, BigInteger.valueOf(now), new Date(now - 86_400_000L),
                            new Date(now + 3_650L * 86_400_000L), dn, kp.getPublic()).build(cs));
            ks.setKeyEntry(alias, kp.getPrivate(), pwd.toCharArray(), new Certificate[]{cert});
            try (FileOutputStream out = new FileOutputStream(f)) {
                ks.store(out, pwd.toCharArray());
            }
            log.info("[SIGN] 已生成自签证书并保存到 {}", f.getAbsolutePath());
        }
        if (!ks.containsAlias(alias)) {
            throw new IllegalStateException("密钥库中没有证书别名 " + alias + "（" + f.getAbsolutePath() + "）");
        }
        privateKey = (PrivateKey) ks.getKey(alias, pwd.toCharArray());
        chain = ks.getCertificateChain(alias);
        if (chain == null || chain.length == 0) throw new IllegalStateException("证书链为空：别名 " + alias);
        cachedAlias = alias;
    }
}
