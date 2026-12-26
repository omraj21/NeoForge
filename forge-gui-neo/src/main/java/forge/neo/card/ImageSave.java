package forge.neo.card;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import javax.imageio.ImageIO;

/**
 * Guardar una imagen recien bajada: <b>tal cual llega</b>, despues de mirar que
 * es una imagen.
 *
 * <p>Discord, 14-10-2026, con la calidad "Maxima": <i>"The card art is not
 * downloading on demand, it only shows if I first download the whole set. The
 * Re-download Image button ... returns Couldn't reach Scryfall"</i>. La descarga
 * de una carta suelta ({@code NeoImageFetcher.doFetch}) hacia lo mismo que el
 * Swing de Forge: {@code ImageIO.read} y {@code ImageIO.write(img, "jpg", ...)}.
 * El PNG de Scryfall trae <b>transparencia</b> (las esquinas redondeadas), y el
 * escritor JPG de Java no sabe escribir una imagen con alfa: devuelve
 * {@code false} sin escribir nada. O sea que en "Maxima" no bajaba ni una carta
 * suelta, y el boton de volver a bajarla lo contaba como "sin red". Lo de la
 * expansion entera si salia porque eso lo baja el descargador de Forge, que
 * copia los bytes tal cual.
 *
 * <p>Y ademas volver a escribir en JPG <b>perdia calidad</b> en las otras dos:
 * recomprimir un JPG lo vuelve a comprimir (calidad 0,75 de fabrica). Asi que
 * ahora se hace como el descargador de Forge: los bytes de Scryfall, sin tocar.
 * Lo que si se conserva es mirar ANTES que se puede decodificar, para no dejar
 * en la cache una pagina de error servida con un 200 o una descarga cortada.
 *
 * <p>El fichero se sigue llamando {@code .jpg} aunque dentro haya un PNG: es el
 * nombre con el que lo buscan Forge y {@link ImageQuality#exactFile}, y quien lo
 * abre (JavaFX, {@code ImageIO}, cualquier visor) mira el contenido, no la
 * extension. Es lo mismo que ya hacia la descarga por expansion.
 *
 * <p>La excepcion es el WebP: ese se pasa a JPEG ({@link WebpImages}).
 *
 * <p>Sin motor ni JavaFX: lo prueba {@code run.cmd imagecheck}.
 */
public final class ImageSave {

    private ImageSave() {
    }

    /**
     * Escribe {@code bytes} en {@code destination} si son una imagen que se
     * puede decodificar. Pasa por un temporal para que nadie lea una descarga a
     * medias; si algo falla, lo que hubiera en {@code destination} se queda como
     * estaba. Ver {@link #replace}.
     *
     * @return si ha quedado guardada
     */
    public static boolean save(final byte[] downloaded, final File destination) throws IOException {
        // UN WEBP SE GUARDA EN JPEG (18-12-2026). Desde el 1-1-2027 Scryfall
        // sirve el recorte de arte y la calidad "alta" solo en WebP, y esta
        // cache la leen tambien la Aventura y el Forge instalado, que no saben
        // abrirlo. Es la unica vez que se recomprime: lo demas, tal cual.
        // Ver WebpImages y ScryfallVersions.
        final byte[] bytes = ScryfallVersions.isWebp(downloaded) ? WebpImages.toJpeg(downloaded) : downloaded;
        if (bytes == null || bytes.length == 0
                || ImageIO.read(new ByteArrayInputStream(bytes)) == null) {
            return false;
        }
        replace(new ByteArrayInputStream(bytes), destination);
        return true;
    }

    /**
     * Cambia {@code destination} por lo que da {@code source}, o la deja como
     * estaba (26-12-2026). Cada descarga con su temporal: con un nombre fijo,
     * dos de la misma carta a la vez escribian en el mismo. Y con
     * {@code ATOMIC_MOVE}, que pisa la de antes o falla sin tocarla (en Windows,
     * si otro hilo la tiene abierta); {@code REPLACE_EXISTING} la borra primero.
     */
    public static void replace(final InputStream source, final File destination) throws IOException {
        final File folder = destination.getAbsoluteFile().getParentFile();
        folder.mkdirs();
        final Path tmp = Files.createTempFile(folder.toPath(), "neo-img", ".tmp");
        try {
            // Se vuelve a crear, con los permisos de siempre: el de
            // createTempFile solo lo puede leer su duenyo.
            Files.copy(source, tmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp, destination.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            tmp.toFile().delete();
        }
    }
}
