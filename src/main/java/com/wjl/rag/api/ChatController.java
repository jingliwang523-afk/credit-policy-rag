package com.wjl.rag.api;

import com.wjl.rag.api.dto.ChatRequest;
import com.wjl.rag.api.dto.ChatResponse;
import com.wjl.rag.generate.AnswerResult;
import com.wjl.rag.retrieve.RetrievedClause;
import com.wjl.rag.service.ChatService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping("/chat")
    public ChatResponse chat(@Valid @RequestBody ChatRequest request) {
        AnswerResult result = chatService.ask(request.question(), request.asOf(), true);
        List<Long> retrievedIds = result.candidates() == null ? List.of()
                : result.candidates().stream().map(RetrievedClause::id).toList();
        // 注意：答案里的 latencyMs 只算生成阶段，这里返回端到端耗时更贴近用户体感
        return new ChatResponse(result.answer(), result.citations(),
                result.latencyMs(), result.confidence(), result.degraded(), retrievedIds,
                result.cost(), result.promptTokens(), result.completionTokens());
    }
}
