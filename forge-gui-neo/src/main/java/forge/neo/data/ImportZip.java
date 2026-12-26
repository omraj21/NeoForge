package forge.neo.data;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * El zip que se importa, sin fiarse de el. De uno roto o hecho a mala idea
 * puede salir mas de lo que cabe en el disco o en la memoria: se cuenta lo que
 * sale de verdad, que lo que dice cada entrada puede ser mentira. Y se
 * comprueba que es lo que se guardo, que {@link ZipFile} no lo mira y un mazo
 * estropeado entraba sin avisar (26-12-2026).
 */
final class ImportZip implements Closeable {

    /** Lo que mas pesa en una copia de verdad: la musica, y las imagenes que haya puesto el jugador. */
    static final int MAX_ENTRIES = 200_000;
    static final long MAX_BYTES = 4L << 30;
    /** Lo que se lee a la memoria: el manifiesto, los ajustes, un mazo. Son unos KB. */
    static final long MAX_SMALL = 16L << 20;

    private final ZipFile zip;
    private long left;

    ImportZip(final File file, final int maxEntries, final long maxBytes) throws IOException {
        zip = new ZipFile(file);
        left = maxBytes;
        final int n = zip.size();
        if (n > maxEntries) {
            zip.close();
            throw new NeoBackup.Refused("damaged-backup: " + n + " files");
        }
    }

    List<? extends ZipEntry> entries() {
        return Collections.list(zip.entries());
    }

    ZipEntry entry(final String name) {
        return zip.getEntry(name);
    }

    /** Para leerla entera, de {@code read(byte[])} en {@code read(byte[])}: al acabar se sabe si estaba bien. */
    InputStream open(final ZipEntry e) throws IOException {
        return open(e, left);
    }

    private InputStream open(final ZipEntry e, final long max) throws IOException {
        return new CheckedInputStream(zip.getInputStream(e), new CRC32()) {
            private long total;

            @Override
            public int read(final byte[] b, final int off, final int len) throws IOException {
                final int n = super.read(b, off, len);
                total += Math.max(n, 0);
                left -= Math.max(n, 0);
                if (total > max || n < 0 && e.getCrc() != -1 && e.getCrc() != getChecksum().getValue()) {
                    throw damaged(e);
                }
                return n;
            }
        };
    }

    /** Un fichero pequenyo, a la memoria. */
    byte[] read(final ZipEntry e) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = open(e, Math.min(left, MAX_SMALL))) {
            NeoBackup.copy(in, out);
        }
        return out.toByteArray();
    }

    /**
     * Unos ajustes. Por bytes, como los guarda NeoSettings (ISO-8859-1 con
     * escapes): con un Reader UTF-8 "Evasion" con acento salia rota, tambien en
     * el nombre de la clave, y el draft o el torneo con ese nombre no se
     * encontraba (26-12-2026).
     */
    Properties settings(final ZipEntry e) throws IOException {
        final byte[] content = read(e);
        // Lo mismo que mira SafeFiles.load. Con unos vacios, Reemplazar borraria su
        // run y sus drafts, y no porque en la copia no los hubiera.
        boolean broken = content.length == 0;
        for (final byte b : content) {
            broken |= b == 0;
        }
        final Properties p = new Properties();
        try {
            p.load(new ByteArrayInputStream(content));
        } catch (final IllegalArgumentException ex) {
            broken = true;
        }
        if (broken) {
            throw damaged(e);
        }
        return p;
    }

    private static IOException damaged(final ZipEntry e) {
        return new NeoBackup.Refused("damaged-backup: " + e.getName());
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }
}
