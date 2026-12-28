package com.xenoamess.cyan_potion.laevateinn.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Failure;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Kind;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchTools;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FilterReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** Local memory ceilings. These are not model context limits or subscription quotas. */
final class ResponseBounds {
    static final int REQUEST_BYTES = 8 << 20;
    static final int EVENT_CHARS = 4 << 20;
    static final int TEXT_CHARS = 1 << 20;
    final int requestBytes, eventChars, textChars;
    final boolean stageReply;
    private final Consumer<String> preview;
    private int available = TEXT_CHARS;

    ResponseBounds(Consumer<String> preview, boolean stageReply) {
        this.preview = preview;
        this.stageReply = stageReply;
        requestBytes = stageReply ? ResearchTools.REPLY_BUFFER : REQUEST_BYTES;
        eventChars = stageReply ? ResearchTools.REPLY_BUFFER : EVENT_CHARS;
        textChars = stageReply ? ResearchTools.REPLY_BUFFER : TEXT_CHARS;
    }

    void resetPreview() { available = TEXT_CHARS; }

    // The wire stream includes repeated text in deltas, snapshots and the terminal frame.
    long responseBytes() { return stageReply ? Runtime.getRuntime().maxMemory() / 4 : 64L << 20; }

    // The desktop appends previews across all continuations of a turn. Never clip a single delta.
    void accept(String delta) throws Failure {
        if (delta.length() > available) {
            // Research envelopes are consumed from the validated terminal frame. Stop previewing
            // when the display fills, without discarding the terminal reply or accepting a fragment.
            if (!stageReply) throw new Failure(Kind.INCOMPLETE, "output_too_long");
            available = 0;
            return;
        }
        available -= delta.length();
        if (!delta.isEmpty()) preview.accept(delta);
    }

    // Include tool history, document content and JSON escaping in the same allowance.
    byte[] encode(JsonNode request) throws IOException {
        var body = new ByteArrayOutputStream();
        ResponseTransport.JSON.writeValue(new OutputStream() {
            private void reserve(int count) throws Failure {
                if (count > requestBytes - body.size()) throw new Failure(Kind.INCOMPLETE, "input_too_long");
            }

            @Override public void write(int b) throws IOException {
                reserve(1);
                body.write(b);
            }

            @Override public void write(byte[] bytes, int offset, int count) throws IOException {
                reserve(count);
                body.write(bytes, offset, count);
            }
        }, request);
        return body.toByteArray();
    }

    // Reject an overlong unterminated line while decoding, before BufferedReader can retain the full body.
    BufferedReader lines(InputStream body) {
        return new BufferedReader(new FilterReader(new InputStreamReader(body, StandardCharsets.UTF_8.newDecoder())) {
            private int length;

            @Override public int read(char[] buffer, int offset, int count) throws IOException {
                int read = super.read(buffer, offset, count);
                for (int i = offset; i < offset + read; i++) {
                    if (buffer[i] == '\n' || buffer[i] == '\r') length = 0;
                    else if (++length > eventChars) throw new Failure(Kind.INCOMPLETE, "output_too_long");
                }
                return read;
            }
        });
    }
}
