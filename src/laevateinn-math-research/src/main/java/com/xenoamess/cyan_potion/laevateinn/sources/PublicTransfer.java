package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint.Failure;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint.FetchException;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint.Sender;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import static com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint.check;

/** One anonymous transfer. Redirects, partial responses and the final document have separate checks. */
final class PublicTransfer {
    enum Media {
        PDF("application/pdf"), HTML("text/html"), JSON("application/json"),
        ARTICLE("application/pdf, text/html, application/xhtml+xml");

        final String accept;
        Media(String accept) { this.accept = accept; }

        boolean matches(String type) {
            return switch (this) {
                case HTML -> "text/html; charset=utf-8".equalsIgnoreCase(type);
                case JSON -> type.matches("(?i)application/json(?:; *charset=utf-8)?");
                case PDF -> accept.equalsIgnoreCase(type);
                case ARTICLE -> type.matches("(?i)(?:application/(?:pdf|octet-stream|xhtml\\+xml)|text/html)(?:;.*)?");
            };
        }
    }

    record Result(URI uri, HttpHeaders headers, byte[] body, List<String> route) {
        boolean html() {
            return headers.firstValue("Content-Type").orElse("").matches("(?i)(?:text/html|application/xhtml\\+xml)(?:;.*)?");
        }
    }

    private final BooleanSupplier active;
    private final Sender sender;
    private final Duration timeout;
    private final LinkedHashSet<String> route = new LinkedHashSet<>();

    PublicTransfer(BooleanSupplier active, Sender sender, Duration timeout) {
        this.active = active;
        this.sender = sender;
        this.timeout = timeout;
    }

    Result get(URI uri, Media media) throws IOException, InterruptedException {
        long started = System.nanoTime();
        while (true) {
            check(active);
            if (!route.add(uri.toString())) throw new FetchException(Failure.HTTP_STATUS).measured(0, started);
            var chunks = new Chunks();
            HttpResponse<byte[]> reply;
            try {
                reply = download(uri, media, chunks);
            } catch (FetchException failure) {
                throw failure.measured(chunks.size, started);
            }
            if (!redirect(reply.statusCode())) return new Result(uri, chunks.headers, reply.body(), List.copyOf(route));
            if (System.nanoTime() - started >= timeout.toNanos()) throw new FetchException(Failure.TIMEOUT).measured(0, started);
            try {
                URI next = PublicAddress.resolve(uri, reply.headers().firstValue("Location").orElseThrow());
                // An external host cannot attest to an official article or version.
                if ((media == Media.JSON || media == Media.HTML) && !uri.getHost().equals(next.getHost()))
                    throw new IOException();
                var journal = DmtcsArticle.parse(uri.toString().replaceFirst("/json$", ""));
                if (journal.isPresent() && next.getHost().equals(uri.getHost())
                        && DmtcsArticle.parse(next.toString().replaceFirst("/json$", ""))
                        .filter(other -> other.id().equals(journal.get().id())).isEmpty()) throw new IOException();
                uri = next;
            } catch (IOException | RuntimeException invalid) {
                throw new FetchException(Failure.HTTP_STATUS).measured(0, started);
            }
        }
    }

    private static boolean redirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private HttpResponse<byte[]> download(URI uri, Media media, Chunks chunks) throws IOException, InterruptedException {
        while (true) {
            check(active);
            int offset = chunks.size;
            var builder = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", media.accept)
                    .header("User-Agent", "Laevateinn/1.0 (citation lookup)");
            if (media == Media.JSON || offset > 0) builder.header("Accept-Encoding", "identity");
            if (offset > 0) builder.header("Range", "bytes=" + offset + "-").header("If-Range", chunks.validator);
            var body = new Body(chunks, media, offset);
            try {
                HttpResponse<byte[]> response = send(builder.GET().build(), body);
                check(active);
                if (!uri.equals(response.uri()) || response.previousResponse().isPresent())
                    throw new FetchException(Failure.RESPONSE_FORMAT);
                body.validate(response.statusCode(), response.headers());
                if (redirect(response.statusCode())) return response;
                var data = response.body();
                if (data == null || data.length == 0 || data.length > chunks.limit
                        || chunks.total >= 0 && data.length != chunks.total)
                    throw new FetchException(Failure.RESPONSE_FORMAT);
                return response;
            } catch (FetchException failure) {
                check(active);
                // Only a new contiguous prefix of the same strongly validated representation permits a retry.
                if (chunks.validator == null || chunks.size <= offset || chunks.size >= chunks.total
                        || body.rejected || failure.failure() == Failure.HTTP_STATUS) throw failure;
            } catch (RuntimeException invalid) {
                throw new FetchException(Failure.RESPONSE_FORMAT);
            }
        }
    }

    private HttpResponse<byte[]> send(HttpRequest request, Body body) throws IOException, InterruptedException {
        try {
            var future = sender.send(request, body);
            try {
                long start = System.nanoTime();
                while (true) {
                    check(active);
                    long idle = System.nanoTime() - Math.max(start, body.progress);
                    long left = timeout.toNanos() - idle;
                    if (left <= 0) throw new FetchException(Failure.TIMEOUT);
                    try {
                        return future.get(Math.min(left, TimeUnit.MILLISECONDS.toNanos(200)), TimeUnit.NANOSECONDS);
                    } catch (TimeoutException waiting) {
                        // Recheck both authorization and the time of the most recent chunk.
                    }
                }
            } finally {
                body.freeze();
                if (!future.isDone()) future.cancel(true);
            }
        } catch (InterruptedException cancelled) {
            throw new InterruptedException("已取消获取公开原文。");
        } catch (FetchException failure) {
            throw failure;
        } catch (IOException | ExecutionException | RuntimeException failure) {
            check(active);
            throw new FetchException(PublicPreprint.transportFailure(failure, body.stage));
        }
    }

    /** Keep only received blocks. A declared length alone never triggers allocation. */
    private static final class Chunks {
        private final List<byte[]> blocks = new ArrayList<>();
        private static final int BLOCK = 32 * 1024;
        private int size, limit, total = -1;
        private String validator;
        private HttpHeaders headers;

        void append(ByteBuffer buffer) {
            int bound = total < 0 ? limit : total;
            if (buffer.remaining() > bound - size) throw new IllegalArgumentException();
            while (buffer.hasRemaining()) {
                int index = size % BLOCK;
                if (index == 0) blocks.add(new byte[BLOCK]);
                int count = Math.min(buffer.remaining(), BLOCK - index);
                buffer.get(blocks.getLast(), index, count);
                size += count;
            }
        }

        byte[] join() {
            if (size > PaperPdf.bookByteBudget()) throw new IllegalArgumentException();
            byte[] data = new byte[size];
            int position = 0;
            for (byte[] block : blocks) {
                int count = Math.min(BLOCK, data.length - position);
                System.arraycopy(block, 0, data, position, count);
                position += count;
            }
            blocks.clear();
            return data;
        }
    }

    private static final class Body implements HttpResponse.BodyHandler<byte[]>, HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final Chunks chunks;
        private final Media media;
        private final int offset;
        private volatile Failure stage = Failure.CONNECTION;
        private volatile long progress = System.nanoTime();
        private Flow.Subscription subscription;
        private boolean frozen, rejected;

        Body(Chunks chunks, Media media, int offset) {
            this.chunks = chunks;
            this.media = media;
            this.offset = offset;
        }

        @Override public synchronized HttpResponse.BodySubscriber<byte[]> apply(HttpResponse.ResponseInfo info) {
            if (frozen) throw new IllegalArgumentException();
            try {
                validate(info.statusCode(), info.headers());
            } catch (FetchException failure) {
                stage = failure.failure();
                throw new IllegalArgumentException();
            }
            progress = System.nanoTime();
            if (redirect(info.statusCode())) return HttpResponse.BodySubscribers.replacing(new byte[0]);
            return this;
        }

        void validate(int status, HttpHeaders headers) throws FetchException {
            if (offset == 0 && redirect(status) && headers.allValues("Location").size() == 1) return;
            if (status != (offset == 0 ? 200 : 206)) throw new FetchException(Failure.HTTP_STATUS);
            stage = Failure.RESPONSE_FORMAT;
            var types = headers.allValues("Content-Type");
            var sizes = headers.allValues("Content-Length");
            if (types.size() != 1 || !media.matches(types.getFirst())
                    || !headers.allValues("Location").isEmpty() || !headers.allValues("Content-Encoding").isEmpty()
                    || sizes.size() > 1 || !sizes.isEmpty() && !sizes.getFirst().matches("[1-9][0-9]{0,9}"))
                throw new FetchException(Failure.RESPONSE_FORMAT);
            long size = headers.firstValueAsLong("Content-Length").orElse(-1);
            var range = headers.allValues("Content-Range");
            var validators = headers.allValues("ETag");
            if (offset == 0) {
                // A byte snapshot, parser and final copy must fit at once. Text parsing also expands to objects.
                boolean pdf = types.getFirst().matches("(?i)application/(?:pdf|octet-stream)(?:;.*)?");
                if (chunks.limit == 0) chunks.limit = PaperPdf.bookByteBudget() / (pdf ? 2 : 16);
                if (!range.isEmpty() || size > chunks.limit) throw new FetchException(Failure.RESPONSE_FORMAT);
                chunks.headers = headers;
                chunks.total = (int) size;
                if (pdf && size > 0 && validators.size() == 1 && validators.getFirst().matches("\"[!#-~]+\"")
                        && "bytes".equalsIgnoreCase(headers.firstValue("Accept-Ranges").orElse("")))
                    chunks.validator = validators.getFirst();
            } else if (!types.equals(chunks.headers.allValues("Content-Type"))
                    || !validators.equals(List.of(chunks.validator)) || size != -1 && size != chunks.total - offset
                    || !range.equals(List.of("bytes " + offset + "-" + (chunks.total - 1) + "/" + chunks.total))) {
                throw new FetchException(Failure.RESPONSE_FORMAT);
            }
        }

        synchronized void freeze() { frozen = true; }
        @Override public CompletableFuture<byte[]> getBody() { return result; }

        @Override public void onSubscribe(Flow.Subscription sub) {
            subscription = sub;
            sub.request(1);
        }

        @Override public synchronized void onNext(List<ByteBuffer> buffers) {
            if (frozen || result.isDone()) return;
            try {
                int before = chunks.size;
                long offered = 0;
                for (var buffer : buffers) offered += buffer.remaining();
                if (offered > Math.min(chunks.limit, PaperPdf.bookByteBudget()) - before)
                    throw new IllegalArgumentException();
                for (var buffer : buffers) chunks.append(buffer);
                if (chunks.size > before) progress = System.nanoTime();
                subscription.request(1);
            } catch (RuntimeException tooLarge) {
                rejected = true;
                subscription.cancel();
                result.completeExceptionally(new IOException());
            }
        }

        @Override public void onError(Throwable failure) { result.completeExceptionally(failure); }

        @Override public synchronized void onComplete() {
            if (frozen || result.isDone()) return;
            if (chunks.total >= 0 && chunks.size != chunks.total) result.completeExceptionally(new IOException());
            else try {
                result.complete(chunks.join());
            } catch (RuntimeException tooLarge) {
                result.completeExceptionally(new IOException());
            }
        }
    }
}
