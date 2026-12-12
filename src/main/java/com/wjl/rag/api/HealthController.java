package com.wjl.rag.api;

import com.wjl.rag.api.dto.HealthResponse;
import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.repo.ClauseRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class HealthController {

    private final ClauseRepository clauseRepository;
    private final RagProperties props;

    public HealthController(ClauseRepository clauseRepository, RagProperties props) {
        this.clauseRepository = clauseRepository;
        this.props = props;
    }

    @GetMapping("/health")
    public HealthResponse health() {
        return new HealthResponse("UP", clauseRepository.countAll(),
                props.getLlm().getMode(), props.getEmbedding().getMode());
    }
}
