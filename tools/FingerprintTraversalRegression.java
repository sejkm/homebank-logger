import java.io.StringReader;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

public final class FingerprintTraversalRegression {
    static void append(StringBuilder out, Element element, boolean sequential) {
        out.append('<').append(element.getTagName()).append('>');
        if (sequential) {
            for (var child = element.getFirstChild(); child != null; child = child.getNextSibling())
                if (child instanceof Element nested) append(out, nested, true);
        } else {
            var children = element.getChildNodes();
            for (int i = 0; i < children.getLength(); i++)
                if (children.item(i) instanceof Element nested) append(out, nested, false);
        }
        out.append("</").append(element.getTagName()).append('>');
    }
    public static void main(String[] args) throws Exception {
        var input = "<homebank>\n<!-- ignored -->" + "<ope><split/></ope>\n".repeat(13000) + "</homebank>";
        var root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(new InputSource(new StringReader(input))).getDocumentElement();
        var indexed = new StringBuilder();
        var sequential = new StringBuilder();
        append(indexed, root, false);
        append(sequential, root, true);
        if (!indexed.toString().equals(sequential.toString())) throw new AssertionError("Traversal changed output");
        System.out.println("PASS: identical traversal of 13000 transactions, nested splits, whitespace and comments");
    }
}
