package dev.chekium.app;

/**
 * Runs the app's own check of a server request on a computer, for
 * mobile/test/request.test.mjs. The same ChekiumRequest the Android app uses. The keys
 * that sign here are made by the test and thrown away.
 */
public final class RequestCheck {
    public static void main(String[] args) {
        try {
            switch (args[0]) {
                case "pinned":
                    for (String key : ChekiumRequest.KEYS) System.out.println(key);
                    break;
                case "card": {
                    ChekiumRequest r = ChekiumRequest.open(args[1], args[2], Long.parseLong(args[3]), new String[] { args[4] });
                    if (!r.isCard()) throw new ChekiumRequest.Refused("not a card");
                    System.out.println(r.cardWords(args[5]));
                    System.out.println(r.cardAad());
                    System.out.println(r.text("card"));
                    break;
                }
                case "key": {
                    ChekiumRequest r = ChekiumRequest.open(args[1], args[2], Long.parseLong(args[3]), new String[] { args[4] });
                    if (!r.kind.equals("key")) throw new ChekiumRequest.Refused("not a key request");
                    System.out.println(r.keyWords(args[5]));
                    System.out.println(r.answerAad(args[5]));
                    System.out.println(r.text("key"));
                    break;
                }
                case "answered":
                    System.out.println(ChekiumRequest.answered(args[1]));
                    ChekiumRequest.markAnswered(args[1]);
                    System.out.println(ChekiumRequest.answered(args[1]));
                    break;
                default:
                    System.exit(2);
            }
        } catch (ChekiumRequest.Refused e) {
            System.out.println("refused: " + e.getMessage());
        }
    }
}
