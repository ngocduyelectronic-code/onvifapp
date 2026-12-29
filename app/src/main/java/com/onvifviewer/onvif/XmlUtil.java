package com.onvifviewer.onvif;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/** Phân tích XML an toàn (chống XXE) và vài hàm duyệt cây theo tên cục bộ, bỏ qua tiền tố namespace. */
final class XmlUtil {
    private XmlUtil() {}

    static Document parse(byte[] data) throws OnvifException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.setExpandEntityReferences(false);
            trySet(f, "http://apache.org/xml/features/disallow-doctype-decl", true);
            trySet(f, "http://xml.org/sax/features/external-general-entities", false);
            trySet(f, "http://xml.org/sax/features/external-parameter-entities", false);
            trySet(f, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            trySet(f, XMLConstants.FEATURE_SECURE_PROCESSING, true);
            DocumentBuilder b = f.newDocumentBuilder();
            b.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            b.setErrorHandler(new org.xml.sax.ErrorHandler() {      // không in lỗi ra stderr
                @Override public void warning(org.xml.sax.SAXParseException e) { }
                @Override public void error(org.xml.sax.SAXParseException e) { }
                @Override public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
            });
            return b.parse(new ByteArrayInputStream(data));
        } catch (Exception e) {
            throw new OnvifException(OnvifException.Kind.PARSE, "Phản hồi không phải XML hợp lệ", e);
        }
    }

    private static void trySet(DocumentBuilderFactory f, String feature, boolean value) {
        try {
            f.setFeature(feature, value);
        } catch (Exception ignored) {
            // trình phân tích (ví dụ trên Android) không hỗ trợ tính năng này
        }
    }

    static String local(Node n) {
        String l = n.getLocalName();
        if (l != null) return l;
        String name = n.getNodeName();
        int c = name.indexOf(':');
        return c >= 0 ? name.substring(c + 1) : name;
    }

    /** Các phần tử con trực tiếp có tên cục bộ trùng khớp. */
    static List<Element> children(Element e, String local) {
        List<Element> out = new ArrayList<>();
        if (e == null) return out;
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE && local(n).equals(local)) out.add((Element) n);
        }
        return out;
    }

    static Element child(Element e, String local) {
        List<Element> l = children(e, local);
        return l.isEmpty() ? null : l.get(0);
    }

    /** Phần tử hậu duệ đầu tiên (theo thứ tự tài liệu). */
    static Element first(Element root, String local) {
        if (root == null) return null;
        for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() != Node.ELEMENT_NODE) continue;
            Element e = (Element) n;
            if (local(e).equals(local)) return e;
            Element deeper = first(e, local);
            if (deeper != null) return deeper;
        }
        return null;
    }

    static List<Element> all(Element root, String local) {
        List<Element> out = new ArrayList<>();
        collect(root, local, out);
        return out;
    }

    private static void collect(Element root, String local, List<Element> out) {
        if (root == null) return;
        for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() != Node.ELEMENT_NODE) continue;
            Element e = (Element) n;
            if (local(e).equals(local)) out.add(e);
            collect(e, local, out);
        }
    }

    static String text(Element e) {
        return e == null ? "" : e.getTextContent().trim();
    }

    static String childText(Element e, String local) {
        return text(child(e, local));
    }

    /** Văn bản của phần tử hậu duệ đầu tiên có tên đó, "" nếu không có. */
    static String firstText(Element root, String local) {
        return text(first(root, local));
    }

    static int toInt(String s, int def) {
        try {
            return (int) Math.round(Double.parseDouble(s.trim()));
        } catch (Exception e) {
            return def;
        }
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&apos;"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }
}
