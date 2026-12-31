package lab.modelcore.pack;

import java.io.*;
import java.util.*;

/**
 * Source adapter SPI. Callers choose the adapter explicitly. The exporter never loads code
 * from a model directory. Supply entries sequentially and open asset bytes lazily.
 */
@FunctionalInterface
public interface ModelImporter {
    void read(Sink sink) throws IOException;

    @FunctionalInterface interface Sink { void accept(Entry entry) throws IOException; }
    @FunctionalInterface interface Asset { InputStream open() throws IOException; }

    /**
     * Keys in files are relative to the exported model directory. Exactly one model.bbmodel
     * or model.geo.json is required. Extra files may be PNGs, .png.mcmeta or animation JSON.
     * Options use the ordinary .ui.json schema. The publisher owns id and name.
     */
    record Entry(String originalId,String key,String name,String kind,boolean enabled,boolean authorized,
                 Map<String,Asset> files,Map<String,Object> options,List<String> warnings) {
        public Entry {
            files=Map.copyOf(files);
            options=Collections.unmodifiableMap(new LinkedHashMap<>(options));
            warnings=List.copyOf(warnings);
        }
    }
}
