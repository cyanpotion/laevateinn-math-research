/**
 * Game-side audit contract for the stock Codex 0.180.0 app-server (stdio JSONL).
 *
 * <p>The game creates one {@link com.xenoamess.cyan_potion.laevateinn.codexaudit.ApprovalSession}
 * per paper, registration, attempt, thread and turn. The transport routes server requests to
 * {@code decline} and writes its return value verbatim as the reply. On a malformed request ID,
 * transport failure or exhausted audit capacity it must close the connection and stop the task.
 * Forward lifecycle notifications to {@code observe} in wire order. Close the session on account
 * change, revocation, disconnect or completion. A new attempt always needs a new session.</p>
 *
 * <p>The game alone records player intent. No intent or notification can enable execution.
 * The report distinguishes a refusal prepared locally, a resolved callback and a reported
 * item outcome. None proves containment or absence of side effects. Keep raw envelopes out of
 * logs, saves, and MCP. This package does not start processes, register tools or open sockets.</p>
 */
package com.xenoamess.cyan_potion.laevateinn.codexaudit;
