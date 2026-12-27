package forge.neo.tournament;

import java.util.Locale;

import forge.deck.Deck;
import forge.model.FModel;
import forge.neo.look.NeoLook;
import forge.neo.match.NeoFormat;
import forge.neo.match.NeoGame;
import forge.neo.match.NeoMatchUI;
import forge.neo.quest.NeoCommanderDuels;
import forge.player.GamePlayerUtil;

/**
 * Un cuadro de torneo entero sin ventana: genera los participantes, resuelve
 * los emparejamientos ajenos AL AZAR (aquí no hay mesa que enseñar, así que
 * ni "verla" ni el timeout de una simulación real tienen sentido — eso se
 * comprueba con capturas, no aquí), juega las tuyas con el modo automático
 * hasta quedar eliminado o coronarte campeón, y comprueba que el cuadro se
 * guarda, se recarga y sigue accesible una vez terminado (a diferencia del
 * draft, un torneo completo NO se borra solo: se queda para poder mirarlo).
 *
 * <p>Nada de esto se ve en una captura: el ciclo completo — generar N-1
 * rivales con mazo fijo, resolver emparejamientos, avanzar de ronda, cerrar
 * el cuadro — sólo se rompe jugando de verdad. Fue también lo que cazó el
 * fallo real de {@code TournamentIO} — ver el javadoc de {@link NeoTournament}.
 *
 * <p>De "ver la partida" se comprueba lo que se apunta al volver de la mesa
 * ({@link #checkWatched}), que no necesita ventana.
 *
 * <p>{@code run.cmd tournamentcheck}
 */
public final class TournamentCheck {

    private TournamentCheck() {
    }

    private static int failed;

    public static void run() {
        failed = 0;
        runAll();
        if (failed > 0) {
            throw new IllegalStateException(failed + " comprobacion(es) del torneo han fallado");
        }
    }

    /** El veredicto de un apartado. El que falla se apunta: {@link #run} sale con error. */
    private static void verdict(final boolean ok, final String good, final String bad) {
        if (ok) {
            System.out.println(good);
        } else {
            fail(bad);
        }
    }

    private static void fail(final String line) {
        failed++;
        System.out.println(line);
    }

    private static void runAll() {
        final long t0 = System.currentTimeMillis();

        // Con un perfil limpio no hay mazos guardados, y sin este no se probaba nada.
        final Deck saved = NeoGame.firstCommanderDeck();
        final Deck mine = saved != null ? saved : NeoCommanderDuels.starter(
                FModel.getMagicDb().getCommonCards().getCard("Krenko, Mob Boss"));
        if (mine == null) {
            fail("  FALLO: no hay ningun mazo de Commander con el que probar.");
            return;
        }

        final NeoTournament tournament = NeoTournament.start(mine, 4, NeoFormat.COMMANDER);
        if (tournament == null) {
            fail("  FALLO: el motor no ha podido generar el cuadro.");
            return;
        }
        final String name = tournament.getName();
        final int size = tournament.getSize();
        System.out.printf(Locale.ROOT, "  Torneo '%s': cuadro de %d (%d rondas)%n",
                name, size, tournament.totalRounds());

        final NeoTournament reloaded = NeoTournament.current();
        final boolean persistOk = reloaded != null && name.equals(reloaded.getName())
                && reloaded.getSize() == size && reloaded.getDeck() != null;
        verdict(persistOk,
                "  OK - el cuadro se guarda y NeoTournament.current() lo recupera igual",
                "  FALLO - la persistencia no cuadra al recargar");

        int rounds = 0;
        while (!tournament.isOver() && rounds < tournament.totalRounds() + 1) {
            // Las ajenas, al azar e instantaneas -- aqui no hay mesa que
            // enseñar, y "ver la partida" es justo lo que este comprobador
            // no puede probar (necesita ventana).
            for (final int[] pair : tournament.pendingMatches()) {
                if (pair[0] != 0 && pair[1] != 0) {
                    tournament.recordRandom(pair[0], pair[1]);
                }
            }
            if (tournament.isOver()) {
                break;
            }
            final Deck rival = tournament.yourOpponentThisRound();
            if (rival == null) {
                break;
            }
            final NeoGame.Result r = NeoGame.play(mine, 1, NeoMatchUI.Mode.AUTO_PLAY, 90, false,
                    null, null, true, NeoFormat.COMMANDER, java.util.List.of(rival), 1);
            final boolean won = r.winner != null
                    && r.winner.equals(GamePlayerUtil.getGuiPlayer().getName());
            tournament.record(won);
            rounds++;
            System.out.printf(Locale.ROOT, "  Tu partida %d: %s%s%n", rounds, won ? "ganada" : "perdida",
                    r.completed ? "" : " (TIMEOUT, no cuenta como fallo del torneo)");
        }
        // Si has quedado eliminado, el cuadro puede seguir SIN ti (rondas
        // restantes, todas ajenas) hasta salir un campeon.
        for (int i = 0; i < tournament.totalRounds() && !tournament.isOver(); i++) {
            for (final int[] pair : tournament.pendingMatches()) {
                tournament.recordRandom(pair[0], pair[1]);
            }
        }

        final boolean finished = tournament.isOver();
        verdict(finished,
                "  OK - el cuadro se cierra de verdad (" + tournament.getStatus() + ")",
                "  FALLO - el torneo se ha quedado a medias");

        final boolean stillThere = finished && NeoTournament.current() != null
                && name.equals(NeoTournament.current().getName());
        verdict(stillThere,
                "  OK - un torneo terminado NO se borra solo: se puede seguir mirando el cuadro",
                "  FALLO - el cuadro ha desaparecido nada mas terminar");

        tournament.abandon();
        final boolean cleaned = NeoTournament.current() == null;
        verdict(cleaned,
                "  OK - abandonar limpia el cuadro y 'torneo actual'",
                "  FALLO - abandonar no ha limpiado el estado");

        System.out.println();
        System.out.println("  -- Estandar --");
        final Deck standardMine = forge.deck.DeckgenUtil.buildCardGenDeck(
                forge.model.FModel.getFormats().getStandard(), true);
        if (standardMine == null) {
            fail("  FALLO: no se ha podido generar un mazo de Estandar para probar.");
        } else {
            final NeoTournament est = NeoTournament.start(standardMine, 4, NeoFormat.ESTANDAR);
            if (est == null) {
                fail("  FALLO: el cuadro de Estandar no se ha podido montar.");
            } else {
                // Pierde el primero, en su primer mantenimiento (ver checkWatched).
                final int[] watched = est.pendingMatches().get(1);
                final NeoGame.Result seen = watchRigged(est, watched, "Immortal Coil");
                verdict(seen.completed
                                && NeoTournament.winnerOf(seen, watched[0], watched[1]) == watched[1],
                        "  OK - una partida vista en Estandar se cierra sola al acabar, y pasa quien gana",
                        "  FALLO - una partida vista en Estandar no se cierra al acabar (acabada: "
                                + (seen.lastGame != null && seen.lastGame.isGameOver())
                                + ", cerrada: " + seen.completed + ", gana " + seen.winner + ")");
                for (final int[] pair : est.pendingMatches()) {
                    est.recordRandom(pair[0], pair[1]);
                }
                final boolean estOk = est.currentRoundIndex() > 0 || est.isOver();
                verdict(estOk,
                        "  OK - Estandar genera rivales y las ajenas se resuelven al azar sin jugar a mano",
                        "  FALLO - el cuadro de Estandar no avanza");
                est.abandon();
            }
        }

        System.out.println();
        System.out.println("  -- Pauper --");
        final java.util.List<Deck> pauperDecks = NeoFormat.PAUPER.decks();
        final Deck pauperMine = pauperDecks.isEmpty()
                ? forge.deck.DeckgenUtil.buildCardGenDeck(NeoFormat.PAUPER.poolFormat(), false)
                : pauperDecks.get(0);
        final NeoTournament pau = NeoTournament.start(pauperMine, 4, NeoFormat.PAUPER);
        if (pau == null) {
            fail("  FALLO: el cuadro de Pauper no se ha podido montar.");
        } else {
            boolean allLegal = true;
            for (int i = 1; i < 4; i++) {
                final Deck d = pau.deckOf(i);
                allLegal &= d != null && NeoFormat.PAUPER.poolFormat().isDeckLegal(d);
            }
            verdict(allLegal,
                    "  OK - Pauper: los tres rivales llevan mazos legales de Pauper",
                    "  FALLO - Pauper: algun rival no es legal en Pauper");
            pau.abandon();
        }

        checkRivalPool(mine);
        checkWatched(mine);

        System.out.printf(Locale.ROOT, "%n  %ds%n", (System.currentTimeMillis() - t0) / 1000);
    }

    /**
     * Rivales sacados de una lista (Discord, 09-12-2026): con una de dos mazos
     * y un cuadro de 4, los tres rivales salen de ella (uno repetido) y no son
     * tu mazo mientras haya otros; una lista sin nada jugable no monta cuadro.
     */
    private static void checkRivalPool(final Deck mine) {
        System.out.println();
        System.out.println("  -- Rivales de una lista --");
        final java.util.List<Deck> stock = new java.util.ArrayList<>();
        for (final Deck d : NeoFormat.COMMANDER.decks()) {
            if (!NeoFormat.COMMANDER.isMine(d) && !d.getName().equals(mine.getName())) {
                stock.add(d);
            }
        }
        final java.util.List<Deck> pool = TournamentRivals.playable(stock, NeoFormat.COMMANDER);
        if (pool.size() < 2) {
            fail("  FALLO: no hay dos preconstruidos de Commander jugables para probar.");
            return;
        }
        final java.util.List<Deck> two = new java.util.ArrayList<>(pool.subList(0, 2));
        final java.util.List<Deck> withMine = new java.util.ArrayList<>(two);
        withMine.add(mine);
        final NeoTournament t = NeoTournament.start(mine, 4, NeoFormat.COMMANDER, withMine);
        if (t == null) {
            fail("  FALLO: el cuadro con rivales de una lista no se ha podido montar.");
            return;
        }
        final java.util.Set<String> names = new java.util.HashSet<>();
        for (final Deck d : two) {
            names.add(d.getName());
        }
        boolean fromList = true;
        int mineCount = 0;
        final java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 1; i < 4; i++) {
            final Deck d = t.deckOf(i);
            if (d == null) {
                fromList = false;
                continue;
            }
            seen.add(d.getName());
            if (d.getName().equals(mine.getName())) {
                mineCount++;
            } else if (!names.contains(d.getName())) {
                fromList = false;
            }
        }
        verdict(fromList && seen.containsAll(names) && mineCount <= 1,
                "  OK - los rivales salen de la lista (los dos mazos, y el tuyo como mucho al final)",
                "  FALLO - rivales fuera de la lista o tu mazo antes de tiempo: " + seen);
        final NeoTournament reloaded = NeoTournament.current();
        boolean sameAfterReload = reloaded != null;
        for (int i = 1; sameAfterReload && i < 4; i++) {
            sameAfterReload = reloaded.deckOf(i) != null
                    && reloaded.deckOf(i).getName().equals(t.deckOf(i).getName());
        }
        verdict(sameAfterReload,
                "  OK - al recargar, cada rival conserva el mazo de la lista",
                "  FALLO - al recargar los rivales han cambiado de mazo");
        t.abandon();

        final Deck broken = new Deck("Sin comandante");
        final NeoTournament none = NeoTournament.start(mine, 4, NeoFormat.COMMANDER,
                java.util.List.of(broken));
        verdict(none == null,
                "  OK - una lista sin ningun mazo jugable no monta el cuadro",
                "  FALLO - una lista sin mazos jugables ha montado un cuadro");
        if (none != null) {
            none.abandon();
        }
    }

    /**
     * Una partida VISTA solo se apunta si gana uno de los dos (26-12-2026):
     * irse a medias o agotar el tiempo le daba la ronda a uno cualquiera. Y con
     * dos rivales del mismo nombre pasa el que gana, no siempre el primero.
     */
    private static void checkWatched(final Deck mine) {
        System.out.println();
        System.out.println("  -- Partidas vistas en la mesa --");
        final NeoTournament t = NeoTournament.start(mine, 4, NeoFormat.COMMANDER);
        if (t == null) {
            fail("  FALLO: el cuadro para ver partidas no se ha podido montar.");
            return;
        }
        final int[] yours = t.pendingMatches().get(0);
        final int[] theirs = t.pendingMatches().get(1);

        final NeoMatchUI[] table = new NeoMatchUI[1];
        NeoGame.setOnUiForTest(ui -> {
            table[0] = ui;
            leaveOnceStarted(ui);
        });
        final NeoGame.Result left;
        try {
            left = watch(t, theirs, 60);
        } finally {
            NeoGame.setOnUiForTest(null);
        }
        // Al irse, el motor nos suelta un poco antes de dar la partida por acabada.
        // Por su resultado: el isGameOver() de la vista a veces no se entera.
        for (int i = 0; i < 100 && left.lastGame.getOutcome() == null; i++) {
            pause(50);
        }
        verdict(left.lastGame.getOutcome() != null && !table[0].isGamePaused(),
                "  OK - si te vas a medias la partida se acaba, no se queda parada en la memoria",
                "  FALLO - te has ido a medias y la partida sigue en la memoria (acabada: "
                        + (left.lastGame.getOutcome() != null) + ", parada: " + table[0].isGamePaused() + ")");
        verdict(pendingAfter(t, theirs, left),
                "  OK - si te vas a medias no gana nadie: la pareja sigue pendiente",
                "  FALLO - irse a medias ha resuelto la pareja (para el motor gana " + left.winner + ")");
        t.recordRandom(theirs[0], theirs[1]);
        verdict(!isPending(t, theirs),
                "  OK - y despues se puede resolver al azar",
                "  FALLO - y despues no se puede resolver al azar");

        final NeoGame.Result late = watch(t, yours, 1);
        verdict(!late.completed && pendingAfter(t, yours, late) && t.yourOpponentThisRound() != null,
                "  OK - si se agota el tiempo, la tuya sigue pendiente y con su rival",
                "  FALLO - agotar el tiempo ha resuelto la tuya");
        // Que no siga jugandose sola por detras.
        final forge.game.Game game = late.lastGame.getGame();
        game.getAction().invoke(() -> game.setGameOver(forge.game.GameEndReason.AllHumansLost));

        // Gana en su primer mantenimiento, con 40 vidas (van dos, por si el rival
        // empieza y le quita una); y pierde en el primero, con el cementerio vacio.
        final int first = winnerOfTwins(t, yours, "Felidar Sovereign;Felidar Sovereign");
        final int second = winnerOfTwins(t, yours, "Immortal Coil");
        verdict(first == yours[0] && second == yours[1],
                "  OK - con dos rivales del mismo nombre pasa el que gana",
                "  FALLO - con dos rivales del mismo nombre, ganando el primero pasa " + first
                        + " y ganando el segundo, " + second);
        t.abandon();
    }

    /** Irse desde el menu de pausa, con la partida ya empezada. */
    private static void leaveOnceStarted(final NeoMatchUI ui) {
        final Thread leaver = new Thread(() -> {
            while (ui.getGameView() == null || ui.getGameView().getTurn() < 1) {
                pause(50);
            }
            ui.leaveMatch(NeoMatchUI.Exit.MENU);
        }, "tournamentcheck-leave");
        leaver.setDaemon(true);
        leaver.start();
    }

    /** Quien gana si los dos se llaman igual y el primero empieza con esas cartas en la mesa. */
    private static int winnerOfTwins(final NeoTournament t, final int[] pair, final String cards) {
        final java.util.List<String> names = NeoLook.aiNames();
        NeoLook.setAiNames(java.util.List.of("Gemelo", "Gemelo"));
        try {
            return NeoTournament.winnerOf(watchRigged(t, pair, cards), pair[0], pair[1]);
        } finally {
            NeoLook.setAiNames(names);
        }
    }

    /** Verla entera, empezando el primero con esas cartas en la mesa. */
    private static NeoGame.Result watchRigged(final NeoTournament t, final int[] pair, final String cards) {
        NeoGame.setDevRig(cards);
        try {
            return watch(t, pair, 120);
        } finally {
            NeoGame.setDevRig(null);
        }
    }

    /** Como {@code NeoAppTournament.watchPairing}, pero sin mesa. */
    private static NeoGame.Result watch(final NeoTournament t, final int[] pair, final int secs) {
        final Deck a = t.deckOf(pair[0]);
        final Deck b = t.deckOf(pair[1]);
        return NeoGame.play(a, 1, NeoMatchUI.Mode.OBSERVE, secs, false,
                null, null, true, t.getFormat(), java.util.List.of(a, b), 1);
    }

    /** Apunta lo visto como lo apunta {@code watchPairing}, y dice si la pareja sigue pendiente. */
    private static boolean pendingAfter(final NeoTournament t, final int[] pair, final NeoGame.Result r) {
        final int winner = NeoTournament.winnerOf(r, pair[0], pair[1]);
        if (winner >= 0) {
            t.recordMatch(pair[0], pair[1], winner);
        }
        return isPending(t, pair);
    }

    private static boolean isPending(final NeoTournament t, final int[] pair) {
        return t.pendingMatches().stream().anyMatch(p -> java.util.Arrays.equals(p, pair));
    }

    private static void pause(final long ms) {
        try {
            Thread.sleep(ms);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
