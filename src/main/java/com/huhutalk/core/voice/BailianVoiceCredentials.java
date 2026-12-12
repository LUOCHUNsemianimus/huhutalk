package com.huhutalk.core.voice;

import com.github.tartaricacid.touhoulittlemaid.ai.manager.site.AvailableSites;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.LLMSite;
import com.github.tartaricacid.touhoulittlemaid.ai.service.llm.openai.LLMOpenAISite;

/**
 * 百炼语音凭据入口：<b>只读复用</b> TLM 站点表里 id 精确等于 {@code aliyun} 的
 * {@link LLMOpenAISite#secretKey()}。
 *
 * <h2>边界</h2>
 * <ul>
 *   <li>不做 {@code VisionSites.resolve} 式的默认平台回退；站点不存在、类型不符或
 *       密钥为空都立即抛 {@link VoiceException}。</li>
 *   <li>不复制、不写入、不打印、不记录 key；{@link #toString()} 只暴露是否已配置。</li>
 *   <li>{@link #load()} 必须在服务端主线程调用（会读 TLM 的可变注册表）；
 *       {@link QwenTtsClient} 只接收本类的快照，后台线程不再访问 TLM。</li>
 *   <li>后续可以替换成本模组自己的独立 key 来源，而无需改 QwenTtsClient。</li>
 * </ul>
 */
public final class BailianVoiceCredentials {

    /** 精确读取的 TLM LLM 站点 id，不回退到任何其他 provider。 */
    public static final String SITE_ID = "aliyun";

    private final String secretKey;

    private BailianVoiceCredentials(String secretKey) {
        this.secretKey = secretKey;
    }

    /**
     * 从 TLM 站点表解析一次凭据快照。<b>只在服务端主线程调用。</b>
     *
     * @throws VoiceException 站点缺失、类型不符或密钥为空
     */
    public static BailianVoiceCredentials load() {
        LLMSite site = AvailableSites.LLM_SITES.get(SITE_ID);
        if (site == null) {
            throw new VoiceException(VoiceException.Code.NO_CREDENTIALS,
                    "TLM LLM site '" + SITE_ID + "' is missing");
        }
        if (!(site instanceof LLMOpenAISite openAiSite)) {
            throw new VoiceException(VoiceException.Code.NO_CREDENTIALS,
                    "TLM LLM site '" + SITE_ID + "' is not an LLMOpenAISite");
        }
        String key = openAiSite.secretKey();
        if (key == null || key.isBlank()) {
            throw new VoiceException(VoiceException.Code.NO_CREDENTIALS,
                    "TLM LLM site '" + SITE_ID + "' has no secret key");
        }
        return fromConfiguredKey(key);
    }

    /**
     * 包内生产快照工厂：为后续独立 key 来源（workspace / 模组自有配置）生成不可变
     * 凭据快照。只接受非空 key，不记录也不回显内容。
     *
     * @throws VoiceException {@link VoiceException.Code#NO_CREDENTIALS} key 为空
     */
    static BailianVoiceCredentials fromConfiguredKey(String secretKey) {
        if (secretKey == null || secretKey.isBlank()) {
            throw new VoiceException(VoiceException.Code.NO_CREDENTIALS,
                    "Bailian voice credential key is empty");
        }
        return new BailianVoiceCredentials(secretKey.trim());
    }

    /**
     * 测试专用：不接触 TLM / 真实配置。生产代码不得用这个入口写入或伪造密钥。
     */
    static BailianVoiceCredentials forTesting(String secretKey) {
        return new BailianVoiceCredentials(secretKey == null ? "" : secretKey);
    }

    boolean configured() {
        return !secretKey.isBlank();
    }

    /** 仅包内可见，避免凭据进入 UI / 网络层；调用方不得记录或拼接日志。 */
    String secretKey() {
        return secretKey;
    }

    @Override
    public String toString() {
        return "BailianVoiceCredentials[site=" + SITE_ID + ", configured=" + configured() + "]";
    }
}
