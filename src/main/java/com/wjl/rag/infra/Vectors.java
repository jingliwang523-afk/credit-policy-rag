package com.wjl.rag.infra;

/**
 * float[] ↔ pgvector 文本字面量。
 *
 * <p>不用 com.pgvector 的 PgVector 类型：这里只需要把向量拼成 {@code [1,2,3]} 形式，
 * 交给 SQL 里的 {@code CAST(? AS vector)}。少一个依赖，少一处类型映射的坑。
 */
public final class Vectors {

    private Vectors() {
    }

    public static String toLiteral(float[] vector) {
        if (vector == null || vector.length == 0) {
            throw new RagException("EMPTY_VECTOR", "向量为空，无法写入/检索");
        }
        StringBuilder sb = new StringBuilder(vector.length * 10);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            // Float.toString 与 Locale 无关，避免中文环境下出现小数点逗号
            sb.append(Float.toString(vector[i]));
        }
        sb.append(']');
        return sb.toString();
    }
}
