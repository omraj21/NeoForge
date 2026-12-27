package forge.neo.deck;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.item.PaperCard;

/**
 * <b>"Actualizar desde el enlace" sin abrir el editor</b> (Discord, 01-11-2026:
 * <i>"is there a way to put it on the main Commander screen without having to go
 * to Edit?"</i>).
 *
 * <p>Hace con la lista bajada lo mismo que el editor al actualizar
 * ({@code DeckBuilderScreen.applyImportUrl} con {@code replacing}): vacia el
 * principal, la zona de mando y lo demas que traiga el enlace
 * ({@link DeckEditor#clearForUpdate}), mete la lista ({@link #fill}) y le pone
 * el nombre que tenga alli ({@link DeckEditor#adoptName}, Discord 04-12-2026).
 * Lo demas del mazo — su coleccion, su enlace, la funda — se queda. Y solo
 * guarda si el mazo se puede guardar asi ({@link DeckEditor#blockingProblem}):
 * si no, no toca nada y dice por que, para arreglarlo en el editor.
 *
 * <p>Sin JavaFX: la usa la pantalla de inicio.
 */
public final class DeckUpdate {

    private DeckUpdate() {
    }

    /**
     * @param saved  el mazo guardado de nuevo (el del almacen), o null si no se guardo
     * @param added  cuantas cartas entraron en el principal y en el banquillo
     * @param blocking por que no se guardo (lo dice el editor, ya traducido); null si se guardo
     */
    public record Result(Deck saved, int added, String blocking) {
    }

    /**
     * Si el enlace trae un banquillo de verdad: entonces SUSTITUYE al del mazo,
     * y si no, el del mazo se queda (26-12-2026). Uno que solo tiene al
     * companero no cuenta: vaciar por el perderia las cartas del jugador.
     *
     * <p>Lo preguntan esto, el editor y la primera importacion, para que no
     * digan cosas distintas, y siempre antes de {@link DeckEditor#clearForUpdate}.
     */
    public static boolean bringsSideboard(final Deck loaded) {
        if (!loaded.has(DeckSection.Sideboard)) {
            return false;
        }
        final List<PaperCard> companions = DeckImporter.companionsOf(loaded, true);
        for (final Map.Entry<PaperCard, Integer> e : loaded.get(DeckSection.Sideboard)) {
            if (!companions.contains(e.getKey())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Si el enlace trae cartas de ese mazo aparte (Atracciones...): sustituyen a
     * las del mazo, como el banquillo. Un enlace las deja en el principal y una
     * lista pegada en su seccion ({@code DeckImporter.specialCardsToTheirSection}).
     */
    static boolean bringsExtra(final Deck loaded, final DeckSection section) {
        if (loaded.has(section)) {
            return true;
        }
        for (final Map.Entry<PaperCard, Integer> e : loaded.getMain()) {
            if (DeckEditor.extraSectionOf(e.getKey()) == section) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lo que ha pasado al meter una lista con {@link #fill}.
     *
     * @param added         cuantas cartas entraron, sin contar las zonas de mando
     * @param badCommanders los que no pueden ser comandante de este mazo
     * @param badCompanions los que no se pudieron poner de companero, y por que
     */
    public record Filled(int added, List<PaperCard> badCommanders, Map<PaperCard, String> badCompanions) {
    }

    /**
     * Mete una lista ENTERA en el mazo, quepa o no. Es lo mismo para la primera
     * importacion ({@link DeckImportNew}), para el editor y para actualizar: eran
     * tres copias de esto, y un enlace no dejaba el mismo mazo al importarlo que
     * al actualizarlo (26-12-2026).
     *
     * <p>El comandante, ANTES que las cartas: decide cuales caben. El companero,
     * al final: hasta tener las demas no se sabe si sobra su copia del principal.
     *
     * @param withSideboard si entra su banquillo, con todas las copias del
     *                      companero que traiga ({@link #bringsSideboard}). Si no,
     *                      de el solo se pone al companero
     */
    public static Filled fill(final DeckEditor editor, final Deck loaded, final boolean withSideboard) {
        final List<PaperCard> companions = DeckImporter.companionsOf(loaded, editor.usesCommander());
        final List<PaperCard> badCommanders = new ArrayList<>();
        for (final PaperCard c : loaded.getCommanders()) {
            if (!companions.contains(c) && !editor.setCommander(c)) {
                badCommanders.add(c);
            }
        }
        int added = 0;
        for (final Map.Entry<PaperCard, Integer> e : loaded.getMain()) {
            added += editor.addAnyway(e.getKey(), e.getValue());
        }
        // Lo que ya viene en su mazo aparte: nadie lo leia y se perdia sin decirlo.
        for (final DeckSection s : DeckEditor.EXTRA_SECTIONS) {
            if (loaded.has(s)) {
                for (final Map.Entry<PaperCard, Integer> e : loaded.get(s)) {
                    added += editor.addAnyway(e.getKey(), e.getValue());
                }
            }
        }
        if (withSideboard && loaded.has(DeckSection.Sideboard)) {
            for (final Map.Entry<PaperCard, Integer> e : loaded.get(DeckSection.Sideboard)) {
                added += editor.addSideboardAnyway(e.getKey(), e.getValue());
            }
        }
        // Se queda el primero que valga.
        final Map<PaperCard, String> badCompanions = new LinkedHashMap<>();
        for (final PaperCard c : companions) {
            final String no = editor.adoptCompanion(c);
            if (no == null) {
                break;
            }
            badCompanions.put(c, no);
        }
        return new Filled(added, badCommanders, badCompanions);
    }

    public static Result apply(final DeckContext where, final Deck current, final Deck loaded) {
        final boolean linkHasSideboard = bringsSideboard(loaded);
        DeckEditor editor = DeckEditor.copyOf(where, current);
        editor.clearForUpdate(loaded, linkHasSideboard);
        int added = fill(editor, loaded, linkHasSideboard).added();
        // Un banquillo que no cabe en el formato (15 cartas en Commander) dejaba
        // el mazo sin poder jugarse, y aqui se guarda sin que lo veas: si con el
        // tuyo vale, se queda el tuyo (26-12-2026). El editor no lo hace, porque
        // alli ves el banquillo y lo arreglas antes de guardar.
        if (linkHasSideboard && editor.problem() != null) {
            final DeckEditor mine = DeckEditor.copyOf(where, current);
            mine.clearForUpdate(loaded, false);
            final int without = fill(mine, loaded, false).added();
            if (mine.problem() == null) {
                editor = mine;
                added = without;
            }
        }
        editor.adoptName(loaded.getName());
        final String blocking = editor.blockingProblem();
        if (blocking != null) {
            return new Result(null, added, blocking);
        }
        editor.save();
        return new Result(where.storage().get(editor.getDeck().getName()), added, null);
    }
}
