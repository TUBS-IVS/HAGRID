package hagrid.hannover.demand;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.xml.namespace.QName;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.events.XMLEvent;

/** Keep at most one event in memory, even for a full day of per-link speed updates. */
final class NetworkChanges {
  private NetworkChanges() {}

  static long filter(Path source, Path target, Set<String> links) throws IOException {
    var factory = XMLInputFactory.newDefaultFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    try (var in = new GZIPInputStream(new BufferedInputStream(Files.newInputStream(source)));
        var out = new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(target)))) {
      var reader = factory.createXMLEventReader(in);
      var writer = XMLOutputFactory.newDefaultFactory().createXMLEventWriter(out, "UTF-8");
      var pending = new ArrayList<XMLEvent>();
      var ref = new QName("refId");
      boolean keep = false;
      boolean skipLink = false;
      long written = 0;
      while (reader.hasNext()) {
        var event = reader.nextEvent();
        if (event.isCharacters() && event.asCharacters().isWhiteSpace()) {
          continue;
        }
        if (event.isStartElement()) {
          var start = event.asStartElement();
          switch (start.getName().getLocalPart()) {
            case "networkChangeEvents" -> writer.add(event);
            case "networkChangeEvent" -> {
              keep = false;
              pending.add(event);
            }
            case "link" -> {
              skipLink = !links.contains(start.getAttributeByName(ref).getValue());
              if (!skipLink) {
                keep = true;
                pending.add(event);
              }
            }
            default -> pending.add(event);
          }
        } else if (event.isEndElement()) {
          switch (event.asEndElement().getName().getLocalPart()) {
            case "networkChangeEvents" -> writer.add(event);
            case "networkChangeEvent" -> {
              if (keep) {
                for (var item : pending) {
                  writer.add(item);
                }
                writer.add(event);
                written++;
              }
              pending.clear();
            }
            case "link" -> {
              if (!skipLink) {
                pending.add(event);
              }
            }
            default -> pending.add(event);
          }
        } else if (event.isCharacters()) {
          pending.add(event);
        }
      }
      writer.close();
      reader.close();
      return written;
    } catch (XMLStreamException e) {
      throw new IOException("Cannot filter network changes in " + source, e);
    }
  }
}
