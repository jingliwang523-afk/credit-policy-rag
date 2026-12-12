package com.wjl.rag.repo;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wjl.rag.ingest.DocumentMeta;
import org.springframework.stereotype.Repository;

/**
 * kb_document 的读写。以 {@code source_path} 作为幂等键：同一份 PDF 重复导入
 * 走更新而不是插新行，否则「4 份文件」会越导越多。
 */
@Repository
public class DocumentRepository {

    private final KbDocumentMapper mapper;

    public DocumentRepository(KbDocumentMapper mapper) {
        this.mapper = mapper;
    }

    public long upsert(DocumentMeta meta) {
        KbDocument existing = mapper.selectOne(Wrappers.<KbDocument>lambdaQuery()
                .eq(KbDocument::getSourcePath, meta.sourcePath())
                .last("limit 1"));
        if (existing == null) {
            KbDocument entity = new KbDocument();
            apply(entity, meta);
            mapper.insert(entity);
            return entity.getId();
        }
        apply(existing, meta);
        mapper.updateById(existing);
        return existing.getId();
    }

    private static void apply(KbDocument entity, DocumentMeta meta) {
        entity.setTitle(meta.title());
        entity.setDocNo(meta.docNo());
        entity.setVersion(meta.version());
        entity.setEffectiveFrom(meta.effectiveFrom());
        entity.setEffectiveTo(meta.effectiveTo());
        entity.setStatus(meta.status() == null ? "EFFECTIVE" : meta.status());
        entity.setSourcePath(meta.sourcePath());
    }
}
