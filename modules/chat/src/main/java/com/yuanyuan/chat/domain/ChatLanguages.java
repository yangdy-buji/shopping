package com.yuanyuan.chat.domain;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 文字是什么语言的代码判定：只为“要不要翻译、能不能按中英文检查”，不追求精确。 */
public final class ChatLanguages {

    private static final Pattern CODE = Pattern.compile("[a-z]{2,3}");

    private static final Pattern WORD = Pattern.compile("[\\p{L}']+");

    /** 英文虚词与常见词：短句至少命中一个。 */
    private static final Set<String> ENGLISH = Set.copyOf(List.of(
            ("the a an and or to of for in on at with is are was were be been we you your yours our ours us it its this that these those can could will would may might must should please yes not have has had do does did "
                            + "what which who when where why how i my me if as by from they them their there any some more most many much here thanks thank hello hi hey sure welcome okay ok great sorry happy glad per both each every all also only "
                            + "about into than then so but because while before after up out over under between through just very too now first normally usually typically takes take days weeks working orders prices sizes shipping delivery available quantity depends need needs want let tell know help make made get give choose ask share send")
                    .split(" ")));

    /** 一票否决的非英文词：其他拉丁语言的虚词与询价常用词。 */
    private static final Set<String> FOREIGN = Set.copyOf(List.of(
            ("el la los las de del que para con una por es su sus nosotros podemos puede le les des du et pour avec est sont vous nous votre der das und fur mit ist sind wir sie ihr nicht il di sono possiamo os um uma voce ve bir icin het een voor och "
                            + "gracias merci danke bonjour hola si ola obrigado oui en dias dia entrega livraison jours jour disponible disponibile verfugbar versand kostenlos gratis gratuite gratuit muestras muestra garantia certificado certifie precio prix preis envio hoy "
                            + "semana semanas semaines wochen tage tagen mes meses mois anos ans jahre stuck pieza piezas peca pecas prezzo consegna giorni gratuito campione amostra amostras pronta lieferung muster muestrario descuento remise rabatt sconto desconto existencias magasin lager "
                            + "fabrica usine fabrik proveedor fournisseur lieferant barato diez quince veinte treinta dix quinze vingt trente zehn zwanzig und bis unos")
                    .split(" ")));

    private ChatLanguages() {}

    /** 按文字判断：zh / ja / ko / ru / ar / th / he / hi；拉丁字母一律 en；没有字母返回 fallback。 */
    public static String detect(String text, String fallback) {
        int han = 0;
        int kana = 0;
        int hangul = 0;
        int cyrillic = 0;
        int arabic = 0;
        int thai = 0;
        int hebrew = 0;
        int devanagari = 0;
        int latin = 0;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (!Character.isLetter(c)) {
                continue;
            }
            switch (Character.UnicodeScript.of(c)) {
                case HAN -> han++;
                case HIRAGANA, KATAKANA -> kana++;
                case HANGUL -> hangul++;
                case CYRILLIC -> cyrillic++;
                case ARABIC -> arabic++;
                case THAI -> thai++;
                case HEBREW -> hebrew++;
                case DEVANAGARI -> devanagari++;
                default -> latin++;
            }
        }
        if (kana > 0 && kana * 4 >= han) {
            return "ja";
        }
        // 一个汉字顶一个词：中文里夹英文型号仍是中文
        int words = Math.max(1, latin / 5);
        int best = Math.max(
                han,
                Math.max(hangul, Math.max(cyrillic, Math.max(arabic, Math.max(thai, Math.max(hebrew, devanagari))))));
        if (best == 0) {
            return latin == 0 ? fallback : "en";
        }
        if (latin > 0 && best * 2 < words) {
            return "en";
        }
        if (best == han) {
            return "zh";
        }
        if (best == hangul) {
            return "ko";
        }
        if (best == cyrillic) {
            return "ru";
        }
        if (best == arabic) {
            return "ar";
        }
        if (best == thai) {
            return "th";
        }
        return best == hebrew ? "he" : "hi";
    }

    /** 至少有一个字母（纯数字、符号、表情不用翻译）。 */
    public static boolean hasLetters(String text) {
        return text.codePoints().anyMatch(Character::isLetter);
    }

    /** 是不是英文：见 {@link #english(String, Set)}，没有已知词。 */
    public static boolean looksEnglish(String text) {
        return english(text, Set.of());
    }

    /**
     * 能不能按英文规则检查。任何一句出现其他语言的常用词、或带变音符号的词（不在 known 里）就不算；每一句至少命中一个英文常用词，
     * 或全部由 known（目录、知识库里出现过的词）组成。宁可误判成不是英文。
     */
    public static boolean english(String text, Set<String> known) {
        if (!"en".equals(detect(text, "en"))) {
            return false;
        }
        for (String sentence : text.toLowerCase(Locale.ROOT).replace('’', '\'').split("[!?;\\n]|\\.(?=\\s|$)")) {
            boolean hit = false;
            boolean unknown = false;
            var m = WORD.matcher(sentence);
            while (m.find()) {
                String w = m.group();
                if (ENGLISH.contains(w)) {
                    hit = true;
                    continue;
                }
                if (known.contains(w)) {
                    continue;
                }
                String plain = Normalizer.normalize(w, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
                if (!plain.equals(w) || FOREIGN.contains(plain) || !w.chars().allMatch(c -> c < 128)) {
                    return false;
                }
                if (w.contains("'")) {
                    hit = true;
                } else {
                    unknown = true;
                }
            }
            if (unknown && !hit) {
                return false;
            }
        }
        return true;
    }

    /** 模型给的语言代码取主标签（zh-CN → zh）；不成形的返回 fallback。 */
    public static String primary(String code, String fallback) {
        if (code == null) {
            return fallback;
        }
        String c = code.strip().toLowerCase(Locale.ROOT).split("[-_]", 2)[0];
        return CODE.matcher(c).matches() ? c : fallback;
    }

    /** 提示词里写的目标语言名。 */
    public static String name(String code) {
        return switch (code) {
            case "zh" -> "Simplified Chinese";
            case "en" -> "English";
            default -> Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH);
        };
    }
}
