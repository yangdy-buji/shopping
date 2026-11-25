package com.yuanyuan.chat.domain;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 文字是什么语言的代码判定：只为“要不要翻译、能不能按中英文检查”，不追求精确。 */
public final class ChatLanguages {

    private static final Pattern CODE = Pattern.compile("[a-z]{2,3}");

    private static final Pattern WORD = Pattern.compile("[\\p{L}']+");

    /** 英文词表（常用词 + 礼品、印刷、包装用词，{@code chat/english-words.txt}）；屈折变化另外还原。 */
    private static final Set<String> ENGLISH = words();

    /** 其他拉丁语言的虚词与询价常用词：算非英文词，短句里出现一个、长文里出现两个就不算英文。 */
    private static final Set<String> FOREIGN = Set.copyOf(List.of(
            ("el la las del que para con una por es su sus nosotros podemos puede le les des du et pour avec est sont vous nous votre der das und fur mit ist sind wir sie ihr nicht il di sono possiamo os um uma voce bir icin het een voor och "
                            + "gracias merci danke bonjour hola si ola obrigado oui en dias dia entrega livraison jours jour disponible disponibile verfugbar versand kostenlos gratuite gratuit muestras muestra garantia certificado certifie precio prix preis envio hoy "
                            + "semana semanas semaines wochen tage tagen meses mois anos ans jahre stuck pieza piezas peca pecas prezzo consegna giorni gratuito campione amostra amostras pronta lieferung muster muestrario descuento remise rabatt sconto desconto existencias magasin lager "
                            + "fabrica usine fabrik proveedor fournisseur lieferant barato diez quince veinte treinta dix quinze vingt trente zehn zwanzig bis unos "
                            + "kami semua siap kirim untuk anda yang dan ito agad iyo mga kunnen snel leveren klar tak takk claro esta estan listo listos listas vi har alt pa som jag ich nein ja nao muito bom molto anche siamo")
                    .split(" ")));

    /** 整段至少百分之这么多的词认得是英文。 */
    private static final int TEXT_PERCENT = 75;

    private static final int SENTENCE_PERCENT = 50;
    private static final int SHORT = 5;

    private static Set<String> words() {
        try (InputStream in = ChatLanguages.class.getResourceAsStream("/chat/english-words.txt")) {
            return Set.copyOf(List.of(new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .strip()
                    .split("\\s+")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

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
     * 能不能按英文规则检查：认得的英文词（词表、已知词）占全文四分之三以上，且每一句过半；带变音符号的、其他语言常用的词算不认得。
     * 全大写的缩写与单个字母不计。短句里夹一个其他语言的常用词也不算英文。
     */
    public static boolean english(String text, Set<String> known) {
        if (!"en".equals(detect(text, "en"))) {
            return false;
        }
        int all = 0;
        int good = 0;
        int foreign = 0;
        for (String sentence : text.replace('’', '\'').split("[!?;\\n]|\\.(?=\\s|$)")) {
            int n = 0;
            int ok = 0;
            var m = WORD.matcher(sentence);
            while (m.find()) {
                String raw = m.group();
                if (raw.length() == 1 || raw.chars().allMatch(Character::isUpperCase)) {
                    continue;
                }
                String w = raw.toLowerCase(Locale.ROOT).replaceAll("^'+|'+$", "");
                if (w.isEmpty()) {
                    continue;
                }
                n++;
                if (known.contains(w)) {
                    ok++;
                } else if (FOREIGN.contains(
                        Normalizer.normalize(w, Normalizer.Form.NFD).replaceAll("\\p{M}", ""))) {
                    foreign++;
                } else if (isEnglish(w)) {
                    ok++;
                }
            }
            if (n >= SHORT - 1 && ok * 100 < n * SENTENCE_PERCENT) {
                return false;
            }
            all += n;
            good += ok;
        }
        if (foreign >= 2 || (foreign > 0 && all <= SHORT)) {
            return false;
        }
        return good * 100 >= all * (all <= SHORT ? SENTENCE_PERCENT : TEXT_PERCENT);
    }

    private static boolean isEnglish(String w) {
        if (ENGLISH.contains(w)) {
            return true;
        }
        if (w.length() < 4) {
            return false;
        }
        if (w.endsWith("'s")) {
            return isEnglish(w.substring(0, w.length() - 2));
        }
        if (w.endsWith("ies") || w.endsWith("ied")) {
            return ENGLISH.contains(w.substring(0, w.length() - 3) + "y");
        }
        for (String suffix : List.of("s", "es", "ed", "ing", "ly", "er", "ers", "est", "able")) {
            if (w.endsWith(suffix) && w.length() - suffix.length() >= 3) {
                String stem = w.substring(0, w.length() - suffix.length());
                if (ENGLISH.contains(stem)
                        || ENGLISH.contains(stem + "e")
                        || (stem.charAt(stem.length() - 1) == stem.charAt(stem.length() - 2)
                                && ENGLISH.contains(stem.substring(0, stem.length() - 1)))) {
                    return true;
                }
            }
        }
        return false;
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
