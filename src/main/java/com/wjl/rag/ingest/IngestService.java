package com.wjl.rag.ingest;

import com.wjl.rag.infra.RagException;
import com.wjl.rag.repo.ClauseRepository;
import com.wjl.rag.repo.DocumentRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Service;

/**
 * F1+F2+F3 的入库编排：解析 → 合并表格 → 切分 → 向量化 → 写库。
 *
 * <p>两个关键设计：
 * <ul>
 *   <li><b>嵌入文本 ≠ 入库文本</b>。入库的 {@code content} 是干净原文（F5 要拿它做子串校验），
 *       而送去 embedding 的是「章 + 条号 + 原文」，让向量带上层级上下文，召回更准。
 *       两者混在一起会让「quote 必须是原文子串」这句话变得不成立。</li>
 *   <li><b>先写块再补 parent_id</b>。子块要知道父块的数据库 id，而 id 是数据库给的；
 *       分两步做比在应用层猜 id 简单可靠。</li>
 * </ul>
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    private final PdfParser pdfParser;
    private final TableExtractor tableExtractor;
    private final ClauseSplitter clauseSplitter;
    private final DocumentMetaResolver metaResolver;
    private final DocumentRepository documentRepository;
    private final ClauseRepository clauseRepository;
    private final EmbeddingModel embeddingModel;
    private final EmbeddingGuard embeddingGuard;
    private final com.wjl.rag.retrieve.Bm25Index bm25Index;
    private final com.wjl.rag.infra.RagProperties props;

    public IngestService(PdfParser pdfParser,
                         TableExtractor tableExtractor,
                         ClauseSplitter clauseSplitter,
                         DocumentMetaResolver metaResolver,
                         DocumentRepository documentRepository,
                         ClauseRepository clauseRepository,
                         EmbeddingModel embeddingModel,
                         EmbeddingGuard embeddingGuard,
                         com.wjl.rag.retrieve.Bm25Index bm25Index,
                         com.wjl.rag.infra.RagProperties props) {
        this.pdfParser = pdfParser;
        this.tableExtractor = tableExtractor;
        this.clauseSplitter = clauseSplitter;
        this.metaResolver = metaResolver;
        this.documentRepository = documentRepository;
        this.clauseRepository = clauseRepository;
        this.embeddingModel = embeddingModel;
        this.embeddingGuard = embeddingGuard;
        this.bm25Index = bm25Index;
        this.props = props;
    }

    public ImportResult importDirectory(String dir) {
        Path root = Path.of(dir == null || dir.isBlank() ? props.getIngest().getDocsDir() : dir);
        if (!Files.isDirectory(root)) {
            throw new RagException("DOCS_DIR_NOT_FOUND", "语料目录不存在：" + root.toAbsolutePath());
        }
        List<Path> pdfs;
        try (Stream<Path> stream = Files.list(root)) {
            pdfs = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            throw new RagException("DOCS_DIR_UNREADABLE", "语料目录读取失败：" + e.getMessage(), e);
        }
        if (pdfs.isEmpty()) {
            throw new RagException("NO_PDF_FOUND",
                    "目录里没有 PDF：" + root.toAbsolutePath() + "（请把语料放进该目录）");
        }

        List<DocImport> results = new ArrayList<>();
        for (Path pdf : pdfs) {
            try {
                results.add(importOne(pdf));
            } catch (RagException e) {
                // 单份失败不拖垮整批：其余文件继续，最后把失败清单抛给调用方
                log.error("导入失败：{} → {}", pdf.getFileName(), e.getMessage());
                throw e;
            }
        }
        int total = results.stream().mapToInt(DocImport::clauses).sum();
        log.info("导入完成：{} 份文件，{} 个条款块", results.size(), total);
        return new ImportResult(results.size(), total, results);
    }

    public DocImport importOne(Path pdf) {
        long started = System.currentTimeMillis();
        ParsedDoc parsed = pdfParser.parse(pdf);
        List<TableBlock> tables = tableExtractor.extract(pdf);
        List<RawLine> merged = LayoutMerger.merge(parsed.lines(), tables);

        int maxChars = props.getChunk().getMaxChars();
        int minChars = props.getChunk().getMinChars();
        List<ClauseBlock> blocks = clauseSplitter.split(merged, maxChars, minChars);
        if (blocks.isEmpty()) {
            throw new RagException("NO_CLAUSE_SPLIT",
                    "切分后没有任何条款块：" + pdf.getFileName()
                            + "。请检查该文件是否使用「第X条」体例，或调整 chunk 配置。");
        }

        DocumentMeta meta = metaResolver.resolve(pdf, parsed);

        List<String> embedTexts = new ArrayList<>(blocks.size());
        for (int i = 0; i < blocks.size(); i++) {
            ClauseBlock block = blocks.get(i);
            String text = embedText(block);
            // 子项的语义往往依赖父块的前提（「有下列情形之一的……」），
            // 所以嵌入时把父块内容一并带上；否则问「什么情况下……」时搜不到子项
            if (block.hasParent() && block.parentIdx() < blocks.size()) {
                text = blocks.get(block.parentIdx()).content() + " " + text;
            }
            embedTexts.add(text);
        }
        List<float[]> vectors = embeddingModel.embed(embedTexts);
        if (vectors.size() != blocks.size()) {
            throw new RagException("EMBEDDING_COUNT_MISMATCH",
                    "向量条数与条款块数不一致：" + vectors.size() + " vs " + blocks.size());
        }

        long docId = documentRepository.upsert(meta);
        long[] ids = clauseRepository.upsertAll(docId, blocks, vectors);
        clauseRepository.linkParents(ids, blocks);
        int removed = clauseRepository.deleteFrom(docId, blocks.size() + 1);
        // 记录这批向量是谁生成的，供查询前校验（换 embedding 不同源时直接失败）
        embeddingGuard.stamp();
        // BM25 是内存索引，导入后必须重建，否则检索用的是旧语料
        bm25Index.rebuild();

        long tablesCount = blocks.stream().filter(ClauseBlock::table).count();
        log.info("导入 {}：{} 页 → {} 块（表格 {}，清理尾部 {}），耗时 {}ms",
                pdf.getFileName(), parsed.pageCount(), blocks.size(), tablesCount, removed,
                System.currentTimeMillis() - started);

        return new DocImport(pdf.getFileName().toString(), meta.title(), meta.docNo(), docId,
                blocks.size(), (int) tablesCount, parsed.pageCount(), parsed.droppedLines());
    }

    /**
     * 送去 embedding 的文本：章 + 条号 + 项号 + 原文。
     * 只影响向量，不进 content——F5 的引文校验用的是干净原文。
     */
    private static String embedText(ClauseBlock block) {
        StringBuilder sb = new StringBuilder(block.content().length() + 64);
        if (block.chapter() != null && !block.chapter().isBlank()) {
            sb.append(block.chapter()).append(' ');
        }
        if (block.articleNo() != null && !block.articleNo().isBlank()) {
            sb.append(block.articleNo()).append(' ');
        }
        if (block.itemNo() != null && !block.itemNo().isBlank()) {
            sb.append(block.itemNo()).append(' ');
        }
        return sb.append(block.content()).toString();
    }
}
