package com.platform.support;

import com.platform.ai.AssistantModel;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Stands in for an AI provider. Off unless a test switches it on; then it calls one tool and reports what came back. */
@Component
public class ScriptedModel implements AssistantModel {
    public volatile boolean on;
    public final List<String> offered = new ArrayList<>();

    @Override
    public String name() {
        return "scripted-test-model";
    }

    @Override
    public boolean ready() {
        return on;
    }

    @Override
    public Reply answer(String question, List<Tool> tools) {
        offered.clear();
        tools.forEach(t -> offered.add(t.name()));
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        Tool tool = tools.stream().filter(t -> t.name().equals("best_sellers")).findFirst().orElseThrow();
        Map<String, Object> arguments = Map.of("from", today.minusDays(6).toString(), "to", today.toString());
        List<?> rows = (List<?>) tool.run().apply(arguments);
        return new Reply("You asked: " + question + ". I found " + rows.size() + " dishes: " + rows, List.of(new Call(tool.name(), arguments, rows.size())), 120, 40);
    }
}
