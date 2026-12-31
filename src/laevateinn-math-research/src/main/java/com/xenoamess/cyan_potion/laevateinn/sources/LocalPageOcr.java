package com.xenoamess.cyan_potion.laevateinn.sources;

import com.xenoamess.cyan_potion.laevateinn.paperio.PaperPdf;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Optional on-device Windows OCR. A worker handles one approved snapshot and keeps no page files. */
final class LocalPageOcr implements AutoCloseable {
    record Line(String text, ScanRegion region) {
        @Override public String toString() { return "Line[local OCR]"; }
    }

    /** Map a substring of the lines joined by a single space or newline back to its source rows. */
    static ScanRegion region(List<Line> lines, int start, int end) {
        int offset = 0;
        ScanRegion bounds = null;
        for (var line : lines) {
            if (offset >= end) break;
            offset += line.text.length();
            if (offset > start) bounds = bounds == null ? line.region : bounds.union(line.region);
            offset++;
        }
        return bounds;
    }

    // The script is constant. Its stdin is a binary stream of width, height and gray pixels.
    // Neither PDF bytes, filenames nor any caller-controlled strings enter command arguments.
    private static final String SCRIPT = """
            $ErrorActionPreference = 'Stop'
            Add-Type -AssemblyName System.Runtime.WindowsRuntime
            $ocr = [Windows.Media.Ocr.OcrEngine,Windows.Foundation,ContentType=WindowsRuntime]::TryCreateFromUserProfileLanguages()
            if ($null -eq $ocr) { exit 1 }
            $asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
                $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
                    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
            } | Select-Object -First 1
            $await = $asTask.MakeGenericMethod([Windows.Media.Ocr.OcrResult,Windows.Foundation,ContentType=WindowsRuntime])
            $format = [Windows.Graphics.Imaging.BitmapPixelFormat,Windows.Graphics.Imaging,ContentType=WindowsRuntime]::Gray8
            $source = [IO.BinaryReader]::new([Console]::OpenStandardInput())
            $sink = [IO.BinaryWriter]::new([Console]::OpenStandardOutput())
            while (($w = $source.ReadInt32()) -gt 0) {
                $h = $source.ReadInt32()
                $gray = $source.ReadBytes($w * $h)
                $buffer = [System.Runtime.InteropServices.WindowsRuntime.WindowsRuntimeBufferExtensions]::AsBuffer($gray)
                $image = [Windows.Graphics.Imaging.SoftwareBitmap,Windows.Graphics.Imaging,ContentType=WindowsRuntime]::CreateCopyFromBuffer($buffer,$format,$w,$h)
                try {
                    $result = $await.Invoke($null,@($ocr.RecognizeAsync($image))).GetAwaiter().GetResult()
                    foreach ($line in $result.Lines) {
                        $left = $w
                        $top = $h
                        $right = $bottom = 0
                        foreach ($word in $line.Words) {
                            $r = $word.BoundingRect
                            $left = [Math]::Min([double]$left,$r.Left)
                            $top = [Math]::Min([double]$top,$r.Top)
                            $right = [Math]::Max([double]$right,$r.Right)
                            $bottom = [Math]::Max([double]$bottom,$r.Bottom)
                        }
                        if ($left -ge $right -or $top -ge $bottom -or !$line.Text) { continue }
                        $bytes = [Text.Encoding]::UTF8.GetBytes($line.Text)
                        $sink.Write([int]$bytes.Length)
                        $sink.Write($bytes)
                        $sink.Write([int][Math]::Floor($left))
                        $sink.Write([int][Math]::Floor($top))
                        $sink.Write([int][Math]::Ceiling($right))
                        $sink.Write([int][Math]::Ceiling($bottom))
                    }
                    $sink.Write([int]0)
                    $sink.Flush()
                } finally { $image.Dispose() }
            }
            """;

    private Process worker;
    private DataOutputStream send;
    private DataInputStream receive;
    private boolean disabled;

    /** Check after a recognition attempt, before close. A successful empty reply keeps the worker. */
    boolean unavailable() { return disabled && worker == null; }

    private boolean start() throws IOException {
        if (worker != null) return true;
        if (disabled) return false;
        disabled = true;
        String root = System.getenv("SystemRoot");
        if (root == null || !System.getProperty("os.name").startsWith("Windows")) return false;
        Path shell = Path.of(root, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        if (!shell.isAbsolute() || !Files.isRegularFile(shell)) return false;
        var command = new ProcessBuilder(shell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive",
                "-WindowStyle", "Hidden", "-Command", SCRIPT).directory(shell.getParent().toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        var environment = command.environment();
        environment.keySet().retainAll(Set.of("SystemRoot", "SystemDrive", "WINDIR", "TEMP", "TMP", "TMPDIR",
                "LOCALAPPDATA", "APPDATA", "USERPROFILE", "ProgramFiles", "ProgramData"));
        environment.put("PSModulePath", shell.getParent().resolve("Modules").toString());
        environment.put("PSModuleAnalysisCachePath", "NUL");
        worker = command.start();
        send = new DataOutputStream(new BufferedOutputStream(worker.getOutputStream()));
        receive = new DataInputStream(new BufferedInputStream(worker.getInputStream()));
        return true;
    }

    List<Line> recognize(PDDocument document, int page) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        try {
            if (!start()) return List.of();
            BufferedImage image = PaperPdf.previewPage(document, page - 1, 1800).image();
            var task = new FutureTask<>(() -> exchange(image, page));
            Thread.startVirtualThread(task);
            return task.get();
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } catch (InterruptedIOException stopped) {
            throw stopped;
        } catch (PaperPdf.ImageUnavailable unreadable) {
            return List.of();
        } catch (ExecutionException | IOException | RuntimeException unavailable) {
            close();
            return List.of();
        }
    }

    private List<Line> exchange(BufferedImage image, int page) throws IOException {
        int width = image.getWidth(), height = image.getHeight();
        send.writeInt(Integer.reverseBytes(width));
        send.writeInt(Integer.reverseBytes(height));
        var colors = new int[width];
        var row = new byte[width];
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, colors, 0, width);
            for (int x = 0; x < width; x++) {
                int rgb = colors[x];
                row[x] = (byte) ((77 * (rgb >> 16 & 255) + 150 * (rgb >> 8 & 255) + 29 * (rgb & 255)) >> 8);
            }
            send.write(row);
        }
        send.flush();
        var lines = new ArrayList<Line>();
        long remaining = (long) width * height * 4;
        for (int length; (length = Integer.reverseBytes(receive.readInt())) != 0; ) {
            if (length < 0 || (remaining -= length) < 0) throw new IOException();
            byte[] data = new byte[length];
            receive.readFully(data);
            int left = Integer.reverseBytes(receive.readInt()), top = Integer.reverseBytes(receive.readInt());
            int right = Integer.reverseBytes(receive.readInt()), bottom = Integer.reverseBytes(receive.readInt());
            if (left < 0 || top < 0 || right > width || bottom > height || left >= right || top >= bottom)
                throw new IOException();
            var region = new ScanRegion(page, left * 1000 / width, top * 1000 / height,
                    Math.ceilDiv(right * 1000, width), Math.ceilDiv(bottom * 1000, height));
            String text = new String(data, UTF_8).strip();
            if (!text.isEmpty()) lines.add(new Line(text, region));
        }
        return lines;
    }

    @Override public void close() {
        disabled = true;
        if (worker != null) {
            worker.destroyForcibly();
            worker = null;
        }
    }
}
