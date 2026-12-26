package forge.neo.platform;

import java.io.File;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Vector;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.google.common.reflect.TypeToken;

import forge.gamemodes.match.YieldController;
import forge.gamemodes.match.input.InputQueue;
import forge.gamemodes.quest.bazaar.IQuestBazaarItem;
import forge.localinstance.skin.FSkinProp;
import forge.util.Lang;

/**
 * Lo PRIVADO del motor y de JavaFX que NeoForge toca por su nombre, miembro a
 * miembro ({@code reflectioncheck}).
 *
 * <p>NeoForge no cambia Forge: donde no hay otra puerta, entra por reflexion.
 * El compilador no ve esos nombres, y casi todos esos sitios capturan el error
 * y siguen. Si un Forge nuevo cambia uno, todo compila y esa funcion deja de ir
 * sin decir nada. Esto lo dice en un segundo y con el sitio: es lo primero que
 * hay que pasar al cambiar {@code FORGE_REF} o la version de JavaFX.
 *
 * <p><b>Quien anyada reflexion anyade aqui su linea</b> ({@link #engine},
 * {@link #javaFx} o {@link #adventure}): el sitio, la clase, el miembro y lo que
 * el codigo necesita de el. Ni menos, ni mas: pedir de mas es fallar por cambios
 * que no rompen nada. Los sitios de hoy salen todos con
 * {@code grep -rnE 'getDeclared|getMethod|forName\(|"(forge|com\.sun)\.([a-z]+\.)*[A-Z]'}.
 *
 * <p>Las clases se cargan SIN inicializar y no se lee ni se escribe ningun
 * valor: muchas del motor leen recursos al inicializarse, y aqui no hay motor.
 */
public final class ReflectionCheck {

    private ReflectionCheck() {
    }

    private static int passed;
    private static int failed;
    private static int skipped;

    public static void run() {
        passed = 0;
        failed = 0;
        skipped = 0;
        engine();
        javaFx();
        adventure();
        System.out.printf(Locale.ROOT, "%n  %d bien, %d mal, %d sin poder mirar aqui%n", passed, failed, skipped);
        if (failed > 0) {
            throw new IllegalStateException(failed + " miembro(s) ya no estan como los usa el codigo");
        }
    }

    // ---------------------------------------------------------------
    // La lista
    // ---------------------------------------------------------------

    private static void engine() {
        System.out.println("  El motor (cambia con FORGE_REF)");
        staticField("ArabicLang", "forge.util.Lang", "languages", reads(Map.class, String.class, Lang.class));
        staticField("card/OwnImage", "forge.ImageKeys", "cachedCards", reads(Map.class, String.class, File.class));
        field("deck/BanList", "forge.game.GameFormat", "bannedCardNames", reads(List.class, String.class));
        // El campo es del JDK, pero el objeto es la cola del motor: el dia que
        // deje de ser Observable, ForwarderGuard no blinda nada.
        field("match/ForwarderGuard", "java.util.Observable", "obs", reads(Vector.class), writes(Vector.class),
                on(InputQueue.class));
        field("match/SafeActions", "forge.player.PlayerControllerHuman", "yieldController",
                writes(YieldController.class));
        field("quest/NeoJumpstart", "forge.model.MetaSet", "data", reads(String.class));
        field("quest/NeoQuest", "forge.gamemodes.quest.data.QuestData", "name", writes(String.class));
        field("quest/NeoQuestBazaar", "forge.gamemodes.quest.bazaar.QuestBazaarManager", "items",
                reads(Map.class, String.class, IQuestBazaarItem.class));
        field("quest/NeoQuestBazaar", "forge.gamemodes.quest.bazaar.QuestItemBasic", "icon", reads(FSkinProp.class));
        field("quest/PackContents", "forge.item.BoosterSlot", "baseRarity", reads(String.class));
        field("quest/PackContents", "forge.item.BoosterSlot", "slotPercentages",
                reads(NavigableMap.class, Float.class, String.class));
        staticField("quest/QuestPrices", "forge.gamemodes.quest.QuestSpellShop", "mapPrices", writes(null));
        // Clases que el codigo reconoce por el nombre escrito como texto.
        named("match/NeoMatchUI", "forge.player.RecordActionsMacroSystem$Option");
        named("match/SafeActions", "forge.ai.AvailableActions");
        named("match/TriggerSubject", "forge.gamemodes.net.server.RemoteClientGuiGame");
    }

    private static void javaFx() {
        final String os = forge.neo.data.DataPlaces.platform();
        final boolean windows = "windows".equals(os);
        System.out.println("  JavaFX, el de " + os + " (cambia con javafx.version, en el pom.xml)");
        method("ui/HomeScreen, NeoAppDebug", "javafx.scene.Scene", "processMouseEvent",
                List.of(javafx.scene.input.MouseEvent.class));
        staticMethod("platform/PrismGuard", "com.sun.javafx.tk.quantum.QuantumRenderer", "getInstance",
                List.of(), returns(Executor.class));
        staticMethod("platform/PrismGuard", "com.sun.prism.GraphicsPipeline", "getDefaultResourceFactory",
                List.of(), isPublic());
        // Lo demas de PrismGuard se busca en los objetos con los que dibuja cada
        // sistema: Direct3D en Windows, OpenGL en Linux y Mac.
        final String prism = windows ? "com.sun.prism.d3d.D3D" : "com.sun.prism.es2.ES2";
        inherited("platform/PrismGuard", prism + "ResourceFactory", "getTextureResourcePool", 0);
        inherited("platform/PrismGuard", prism + "VramPool", "used", 0, returns(long.class));
        inherited("platform/PrismGuard", prism + "VramPool", "max", 0, returns(long.class));
        // El vigilante de la pantalla en blanco solo puede funcionar en Windows: con
        // OpenGL no hay getContext() (JavaFX 21.0.5) y se aparta solo. Lo que toca
        // despues esta en una clase que traen todos los sistemas, y se mira en
        // todos: el CI es Linux.
        if (windows) {
            inherited("platform/PrismGuard", "com.sun.prism.d3d.D3DResourceFactory", "getContext", 0);
        } else {
            skip("platform/PrismGuard: com.sun.prism.d3d.D3DResourceFactory.getContext() solo viene en el JavaFX"
                    + " de Windows");
        }
        final String context = windows ? "com.sun.prism.d3d.D3DContext" : "com.sun.prism.impl.ps.BaseShaderContext";
        inheritedField("platform/PrismGuard", context, "externalShader", writes(null));
        inherited("platform/PrismGuard", context, "setExternalShader", 2);
        // Este solo lo usa su prueba a mano (neo.prism.breakTest): sin el, el vigilante va igual.
        inheritedField("platform/PrismGuard", context, "stockShaders", reads(Object[].class));
    }

    private static void adventure() {
        System.out.println("  La Aventura (forge-gui-mobile, cambia con FORGE_REF)");
        // Es otro modulo de Forge: si falta ENTERO no hay nada que mirar, pero si
        // solo falta una de sus clases es que ha cambiado.
        if (!exists("forge.Forge") && !exists("forge.adventure.util.Config")) {
            skip("adventure/*: el modulo de la Aventura no esta en el classpath");
            return;
        }
        staticField("adventure/SceneTrace", "forge.Forge", "transitionScreen");
        staticField("adventure/SceneTrace", "forge.Forge", "lastScene", reads(com.badlogic.gdx.utils.Array.class));
        named("adventure/StarterDeck", "forge.adventure.world.WorldSave", "generateNewWorld");
        field("adventure/UiFileClash", "forge.adventure.util.Config", "Cache",
                reads(Map.class, String.class, com.badlogic.gdx.files.FileHandle.class));
        staticField("adventure/WindowPlacement", "forge.util.Utils", "SCREEN_HEIGHT", reads(float.class));
    }

    // ---------------------------------------------------------------
    // Donde lo busca cada sitio
    // ---------------------------------------------------------------

    private static void field(final String where, final String type, final String name, final Need... needs) {
        line(where, type + "." + name, () -> changed(load(type).getDeclaredField(name), false, needs));
    }

    private static void staticField(final String where, final String type, final String name, final Need... needs) {
        line(where, type + "." + name, () -> changed(load(type).getDeclaredField(name), true, needs));
    }

    private static void method(final String where, final String type, final String name,
                               final List<Class<?>> params, final Need... needs) {
        line(where, type + "." + name + text("(", params, ")"),
                () -> changed(load(type).getDeclaredMethod(name, params.toArray(new Class<?>[0])), false, needs));
    }

    private static void staticMethod(final String where, final String type, final String name,
                                     final List<Class<?>> params, final Need... needs) {
        line(where, type + "." + name + text("(", params, ")"),
                () -> changed(load(type).getDeclaredMethod(name, params.toArray(new Class<?>[0])), true, needs));
    }

    /** Como {@code PrismGuard.method}: en la clase o en un padre, y por el numero de parametros. */
    private static void inherited(final String where, final String type, final String name, final int params,
                                  final Need... needs) {
        line(where, type + "." + name + "(" + (params == 0 ? "" : params + " parametros") + ")",
                () -> changed(withParents(type).flatMap(c -> Arrays.stream(c.getDeclaredMethods()))
                        .filter(m -> m.getName().equals(name) && m.getParameterCount() == params)
                        .findFirst().orElseThrow(NoSuchMethodException::new), false, needs));
    }

    /** Como {@code PrismGuard.field}: en la clase o en un padre. */
    private static void inheritedField(final String where, final String type, final String name,
                                       final Need... needs) {
        line(where, type + "." + name,
                () -> changed(withParents(type).flatMap(c -> Arrays.stream(c.getDeclaredFields()))
                        .filter(f -> f.getName().equals(name))
                        .findFirst().orElseThrow(NoSuchFieldException::new), false, needs));
    }

    /** Una clase que se reconoce por su nombre: basta con que exista. */
    private static void named(final String where, final String type) {
        line(where, type, () -> {
            load(type);
            return null;
        });
    }

    /** Un metodo que se reconoce por su nombre en una traza: con los parametros que sean. */
    private static void named(final String where, final String type, final String method) {
        line(where, type + "." + method, () -> Arrays.stream(load(type).getDeclaredMethods())
                .anyMatch(m -> m.getName().equals(method)) ? null : "no existe");
    }

    private static Stream<Class<?>> withParents(final String type) throws ClassNotFoundException {
        return Stream.iterate(load(type), c -> c != null, c -> c.getSuperclass());
    }

    private static Class<?> load(final String type) throws ClassNotFoundException {
        return Class.forName(type, false, ReflectionCheck.class.getClassLoader());
    }

    private static boolean exists(final String type) {
        try {
            load(type);
            return true;
        } catch (final ClassNotFoundException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------
    // Lo que necesita de el
    // ---------------------------------------------------------------

    /** Algo que el codigo necesita del miembro: null si se cumple, o lo que ha cambiado. */
    private interface Need {
        String broken(Member m);
    }

    /**
     * El codigo lo lee como {@code as}. {@code inside} es lo de entre
     * {@code <>}: el cast no lo mira, y si cambia revienta mas tarde.
     */
    private static Need reads(final Class<?> as, final Class<?>... inside) {
        return m -> {
            final Field f = (Field) m;
            return fits(f.getType(), as) && holds(f.getGenericType(), inside) ? null
                    : "es " + f.getGenericType().getTypeName() + " y el codigo lo lee como " + as.getSimpleName()
                            + (inside.length == 0 ? "" : text("<", List.of(inside), ">"));
        };
    }

    /** {@code Field.getFloat} tambien lee un int o un long: eso no rompe nada. */
    private static boolean fits(final Class<?> type, final Class<?> as) {
        return as.isAssignableFrom(type)
                || as == float.class && type.isPrimitive() && type != double.class && type != boolean.class;
    }

    /** Lo de entre {@code <>}. Un {@code Map} a secas no lo dice: vale. */
    private static boolean holds(final Type type, final Class<?>... inside) {
        if (inside.length == 0 || !(type instanceof ParameterizedType generic)) {
            return true;
        }
        final Type[] real = generic.getActualTypeArguments();
        return real.length == inside.length && IntStream.range(0, real.length)
                .allMatch(i -> inside[i].isAssignableFrom(TypeToken.of(real[i]).getRawType()));
    }

    /** El codigo escribe un {@code value} en el, o null si {@code value} es null. */
    private static Need writes(final Class<?> value) {
        return m -> {
            if (Modifier.isStatic(m.getModifiers()) && Modifier.isFinal(m.getModifiers())) {
                return "es static final: no se puede escribir";
            }
            final Class<?> type = ((Field) m).getType();
            return (value == null ? !type.isPrimitive() : type.isAssignableFrom(value)) ? null
                    : "es " + type.getTypeName() + " y el codigo escribe "
                            + (value == null ? "null" : value.getSimpleName());
        };
    }

    private static Need returns(final Class<?> as) {
        return m -> {
            final Class<?> type = ((Method) m).getReturnType();
            return as.isAssignableFrom(type) ? null
                    : "devuelve " + type.getTypeName() + " y el codigo espera " + as.getSimpleName();
        };
    }

    /** El objeto que se usa es un {@code type}, que lo tiene que heredar. */
    private static Need on(final Class<?> type) {
        return m -> m.getDeclaringClass().isAssignableFrom(type) ? null
                : "ya no sirve: " + type.getName() + " no hereda de " + m.getDeclaringClass().getName();
    }

    /** El codigo lo llama sin {@code setAccessible}. */
    private static Need isPublic() {
        return m -> Modifier.isPublic(m.getModifiers()) && Modifier.isPublic(m.getDeclaringClass().getModifiers())
                ? null : "ya no es publico";
    }

    // ---------------------------------------------------------------

    /** Lo primero que ya no esta como el codigo lo necesita, o null. */
    private static <M extends AccessibleObject & Member> String changed(final M m, final boolean isStatic,
                                                                        final Need... needs) {
        if (Modifier.isStatic(m.getModifiers()) != isStatic) {
            return isStatic ? "ya no es static" : "ahora es static";
        }
        m.setAccessible(true);
        for (final Need n : needs) {
            final String bad = n.broken(m);
            if (bad != null) {
                return bad;
            }
        }
        return null;
    }

    private interface Look {
        String problem() throws ReflectiveOperationException;
    }

    private static void line(final String where, final String what, final Look look) {
        String bad;
        try {
            bad = look.problem();
        } catch (final ClassNotFoundException e) {
            bad = "no existe: falta la clase " + e.getMessage();
        } catch (final NoSuchFieldException | NoSuchMethodException e) {
            bad = "no existe";
        } catch (final ReflectiveOperationException | RuntimeException | LinkageError e) {
            // Sin su --add-opens, por ejemplo.
            bad = "no se puede abrir: " + e;
        }
        if (bad == null) {
            passed++;
            System.out.println("  [ok]    " + where + ": " + what);
        } else {
            failed++;
            System.out.println("  [MAL]   " + where + ": " + what + " " + bad);
        }
    }

    /** Lo que solo se puede mirar en otro sistema, o con otro classpath: no es un fallo. */
    private static void skip(final String what) {
        skipped++;
        System.out.println("  [AVISO] " + what + ": aqui no se puede mirar");
    }

    private static String text(final String open, final List<Class<?>> types, final String close) {
        return types.stream().map(Class::getSimpleName).collect(Collectors.joining(", ", open, close));
    }
}
