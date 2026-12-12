package com.wjl.rag.api;

import com.wjl.rag.api.dto.ImportRequest;
import com.wjl.rag.ingest.IngestService;
import com.wjl.rag.ingest.ImportResult;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class DocumentController {

    private final IngestService ingestService;

    public DocumentController(IngestService ingestService) {
        this.ingestService = ingestService;
    }

    @PostMapping("/documents/import")
    public ImportResult importDocuments(@RequestBody(required = false) ImportRequest request) {
        String dir = request == null ? null : request.dir();
        return ingestService.importDirectory(dir);
    }
}
