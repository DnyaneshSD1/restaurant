package com.platform.ai;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * A language model the assistant may hand typed questions to. None is installed: the platform owner chooses a
 * provider (for example Claude through Amazon Bedrock in an Indian region) and adds one bean implementing this.
 *
 * <p>Rules for any implementation:
 * <ul>
 *   <li>The model sees restaurant data only through {@code tools}. Each tool runs inside the asking restaurant's
 *       transaction, so row-level security stops it reading any other restaurant, whatever it asks for.</li>
 *   <li>Tools return totals about dishes, sales and stock. They never return customer names, phone numbers,
 *       addresses or payment details, so none of these can reach the provider.</li>
 *   <li>Send nothing else from the database, and log no prompt or reply text at INFO.</li>
 * </ul>
 */
public interface AssistantModel {
    /** Shown to the restaurant and stored with each answer, such as "claude-sonnet via Bedrock ap-south-1". */
    String name();

    /** False while the provider is not configured, for example with no credentials; typed questions are then refused. */
    boolean ready();

    Reply answer(String question, List<Tool> tools);

    /** {@code parameters} is a JSON schema. {@code run} returns plain maps and lists, ready to send as JSON. */
    record Tool(String name, String description, Map<String, Object> parameters, Function<Map<String, Object>, Object> run) {}

    record Call(String tool, Map<String, Object> arguments, int rows) {}

    record Reply(String text, List<Call> calls, int inputTokens, int outputTokens) {}
}
