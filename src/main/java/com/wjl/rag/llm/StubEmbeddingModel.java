package com.wjl.rag.llm;

import com.wjl.rag.infra.RagProperties;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * 无 Key 时的确定性向量：字符 1-gram + 2-gram 哈希到 dim 维，再做 L2 归一。
 *
 * <p>存在的意义：<b>只为了把链路跑通</b>——条款切分、入库、检索、引用校验、评测跑批
 * 全都能在没有任何 API Key 的情况下执行一遍，用来发现工程 bug。
 *
 * <p>它<b>不是</b> embedding 模型：没有语义能力，只反映字面重合。
 * 用它跑出来的 Hit@5 <b>不能写进任何结论</b>。配置项 {@code RAG_EMBEDDING_MODE=stub}
 * 默认关闭，README 里也标注为「仅联调」。
 *
 * <p>做法上仍然保持「余弦相似度」语义有效：向量 L2 归一后，
 * {@code 1 - cosine_distance} 正好落在 [0,1]，与真实模型的打分口径一致。
 */
public class StubEmbeddingModel implements EmbeddingModel {

    private final int dim;

    public StubEmbeddingModel(RagProperties.Embedding cfg) {
        this.dim = cfg.getDimensions();
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<String> texts = request.getInstructions();
        List<Embedding> out = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            out.add(new Embedding(vector(texts.get(i)), i));
        }
        return new EmbeddingResponse(out);
    }

    @Override
    public float[] embed(Document document) {
        return vector(document.getFormattedContent());
    }

    @Override
    public float[] embed(String text) {
        return vector(text);
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        List<float[]> out = new ArrayList<>(texts.size());
        for (String text : texts) {
            out.add(vector(text));
        }
        return out;
    }

    @Override
    public int dimensions() {
        return dim;
    }

    private float[] vector(String text) {
        float[] v = new float[dim];
        if (text == null || text.isEmpty()) {
            v[0] = 1f;
            return v;
        }
        String s = text.replaceAll("\\s+", "");
        for (int i = 0; i < s.length(); i++) {
            bump(v, String.valueOf(s.charAt(i)), 1.0f);
            if (i + 1 < s.length()) {
                bump(v, s.substring(i, i + 2), 2.0f);
            }
        }
        return l2(v);
    }

    private void bump(float[] v, String gram, float weight) {
        int idx = Math.floorMod(gram.hashCode(), dim);
        v[idx] += weight;
    }

    private static float[] l2(float[] v) {
        double sum = 0;
        for (float x : v) {
            sum += (double) x * x;
        }
        double norm = Math.sqrt(sum);
        if (norm == 0) {
            v[0] = 1f;
            return v;
        }
        for (int i = 0; i < v.length; i++) {
            v[i] = (float) (v[i] / norm);
        }
        return v;
    }
}
