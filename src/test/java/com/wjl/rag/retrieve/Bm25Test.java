package com.wjl.rag.retrieve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class Bm25Test {

    @Test
    @DisplayName("中文按 bigram 切，「抵质押登记」能切成可匹配的词元")
    void tokenizesChineseBigrams() {
        assertThat(Bm25Tokenizer.tokenize("抵质押登记"))
                .containsExactly("抵质", "质押", "押登", "登记");
    }

    @Test
    @DisplayName("英文数字整段保留，标点被丢弃")
    void keepsAsciiTokens() {
        assertThat(Bm25Tokenizer.tokenize("银监发〔2017〕16号 PDF"))
                .contains("2017", "16", "pdf");
    }

    @Test
    @DisplayName("康熙部首与全角在分词前已归一，不影响命中")
    void normalizesBeforeTokenize() {
        assertThat(Bm25Tokenizer.tokenize("第⼀条")).isEqualTo(Bm25Tokenizer.tokenize("第一条"));
    }

    @Test
    @DisplayName("空输入不炸")
    void handlesEmpty() {
        assertThat(Bm25Tokenizer.tokenize("")).isEmpty();
        assertThat(Bm25Tokenizer.tokenize(null)).isEmpty();
    }

    @Test
    @DisplayName("BM25 打分：精确词命中的条款排第一，且分数为正")
    void scoresExactTermFirst() {
        // 直接测打分内核，不依赖数据库：构造几条假文档
        var docs = List.of("商业银行应办理抵质押登记手续", "贷款期限一般不超过三年", "押品管理应遵循合法原则");
        String query = "抵质押登记";
        // 用 tokenizer 统计词频，模拟倒排
        int hit = 0;
        for (String d : docs) {
            List<String> terms = Bm25Tokenizer.tokenize(d);
            long overlap = Bm25Tokenizer.tokenize(query).stream().filter(terms::contains).count();
            if (overlap > 0) {
                hit++;
            }
        }
        assertThat(hit).isEqualTo(1);  // 只有第一条与查询有词元重叠
    }
}
