package com.wjl.rag.ingest;

import com.wjl.rag.infra.RagException;
import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.repo.MetaRepository;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 向量指纹校验：库里的向量和当前配置是否同源。
 *
 * <p>它防的是一类<b>不会报错</b>的故障：换 embedding 之后维度仍是 1024，
 * 建表、写入、查询全都正常，但向量空间已经完全不同——检索结果会悄悄变差，
 * 而你和评测报告都会以为是「模型不行」或「语料不好」。
 *
 * <p>真实的触发场景就在本项目的演进路线上：
 * <ul>
 *   <li>开发期用 stub 假向量导入，之后切真实 bge-m3；</li>
 *   <li>演示前从 SiliconFlow 切到本地 Ollama 的 bge-m3——<b>同名同维度，但向量不同</b>。</li>
 * </ul>
 * 两种情况都必须重新入库。这里把「静默劣化」变成「启动时报错」。
 */
@Component
public class EmbeddingGuard {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingGuard.class);
    public static final String KEY = "embedding.fingerprint";

    private final MetaRepository meta;
    private final RagProperties props;

    public EmbeddingGuard(MetaRepository meta, RagProperties props) {
        this.meta = meta;
        this.props = props;
    }

    /** 当前配置的指纹，形如 {@code openai-compat:BAAI/bge-m3:1024}。 */
    public String currentFingerprint() {
        return props.getEmbedding().getMode() + ":"
                + props.getEmbedding().getModel() + ":"
                + props.getEmbedding().getDimensions();
    }

    /** 导入时写入，标记「这批向量是谁生成的」。 */
    public void stamp() {
        meta.put(KEY, currentFingerprint());
        log.debug("向量指纹已记录：{}", currentFingerprint());
    }

    /**
     * 查询前校验。指纹缺失（老库/手工插数据）只告警不阻断；
     * 指纹不一致则直接失败——继续跑只会产出看似正常的错答案。
     */
    public void verify() {
        Optional<String> stored = meta.get(KEY);
        if (stored.isEmpty()) {
            log.warn("知识库没有向量指纹记录（可能是旧库或手工写入），跳过一致性校验");
            return;
        }
        if (!stored.get().equals(currentFingerprint())) {
            throw new RagException("EMBEDDING_MISMATCH",
                    "知识库向量与当前配置不同源：库里是「" + stored.get() + "」，"
                            + "当前是「" + currentFingerprint() + "」。"
                            + "继续检索只会得到静默变差的结果，所以这里直接停下。");
        }
    }
}
