package com.github.manevolent.atlas.model.storage;

import com.github.manevolent.atlas.connection.ConnectionType;

import com.github.manevolent.atlas.model.*;
import com.github.manevolent.atlas.model.crypto.MemoryEncryptionType;

import com.github.manevolent.atlas.model.uds.SecurityAccessProperty;
import com.github.manevolent.atlas.ui.behavior.ProgressListener;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.Constructor;
import org.yaml.snakeyaml.inspector.TagInspector;
import org.yaml.snakeyaml.nodes.*;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.serializer.AnchorGenerator;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.*;

import java.util.stream.Collectors;
import java.util.stream.Stream;

public abstract class YamlProjectStorage extends AbstractProjectStorage {
    private static final String fileNameFormat = "%s.%s"; // i.e. to produce 'project.yaml'
    private static final String extension = "yaml";
    private static final String projectFileName = String.format(fileNameFormat, "project", extension);

    private static final Charset charset = StandardCharsets.UTF_16;

    private static final Set<String> acceptableClassNames = Collections.unmodifiableSet(Stream.of(
            Project.class, Scale.class, ScalingOperation.class,
            Series.class, Table.class, Unit.class, UnitClass.class,
            Vehicle.class, Precision.class, MemorySection.class, MemoryParameter.class,
            MemoryByteOrder.class, MemoryAddress.class, DataFormat.class,
            Axis.class, ArithmeticOperation.class, MemoryEncryptionType.class, KeyProperty.class,
            Color.class, SecurityAccessProperty.class, ConnectionType.class,
            Calibration.class, UUID.class, Gauge.class, GaugeSet.class, GaugeDisplayType.class
    ).map(Class::getName).collect(Collectors.toSet()));

    public YamlProjectStorage(ProgressListener listener) {
        super(listener);
    }

    private Entry getPublicProjectFile(Container container) throws IOException {
        return container.getEntry(projectFileName);
    }

    private Entry createPublicProjectFile(Container container) throws IOException {
        return container.createEntry(projectFileName);
    }

    private Entry getConfidentialProjectFile(Container container) throws IOException {
        return container.getEntry("confidential_" + projectFileName);
    }

    private Entry createConfidentialProjectFile(Container container) throws IOException {
        return container.createEntry("confidential_" + projectFileName);
    }

    private Yaml getYaml() {
        TagInspector taginspector = tag -> acceptableClassNames.contains(tag.getClassName());

        LoaderOptions loaderOptions = new LoaderOptions();
        loaderOptions.setMaxAliasesForCollections(1024);
        loaderOptions.setNestingDepthLimit(1024);
        loaderOptions.setTagInspector(taginspector);

        Constructor constructor = new Constructor(loaderOptions);
        DumperOptions dumperOptions = new DumperOptions();
        dumperOptions.setAllowUnicode(true);
        dumperOptions.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        dumperOptions.setSplitLines(false);
        dumperOptions.setAnchorGenerator(new Generator());
        dumperOptions.setLineBreak(DumperOptions.LineBreak.WIN);
        dumperOptions.setTimeZone(TimeZone.getTimeZone("UTC"));

        Representer representer = new Representer(dumperOptions);

        representer.getPropertyUtils().setSkipMissingProperties(true);

        return new Yaml(constructor, representer, dumperOptions);
    }

    @Override
    protected Project readProject(Container container) throws IOException {
        Entry projectFileEntry = getPublicProjectFile(container);
        Project publicProject = projectFileEntry.withRead(inputStream -> {
            try (Reader reader = new InputStreamReader(inputStream, charset)) {
                return getYaml().load(reader);
            }
        });

        Entry confidentialFileEntry = getConfidentialProjectFile(container);
        if (confidentialFileEntry != null) {
            Project confidentialProject = confidentialFileEntry.withRead(inputStream -> {
                try (Reader reader = new InputStreamReader(inputStream, charset)) {
                    return getYaml().load(reader);
                }
            });

            publicProject.merge(confidentialProject);
        }

        return publicProject;
    }

    @Override
    protected void writeProject(Project project, Container container) throws IOException {
        Entry projectFileEntry = createPublicProjectFile(container);
        projectFileEntry.withWrite(os -> {
            try (Writer writer = new OutputStreamWriter(os, charset)) {
                getYaml().dump(project.asPublicProject(), writer);
            }
        });

        if (canWriteConfidentialData()) {
            Entry confidentialFileEntry = createConfidentialProjectFile(container);
            confidentialFileEntry.withWrite(os -> {
                try (Writer writer = new OutputStreamWriter(os, charset)) {
                    getYaml().dump(project.asConfidentialProject(), writer);
                }
            });
        }
    }

    public static class Factory implements ProjectStorageFactory {
        @Override
        public ProjectStorage createStorage(ProgressListener progressListener) {
            return new ZipProjectStorage(progressListener);
        }
    }

    public static class Generator implements AnchorGenerator {
        private final Set<Long> nodeIds = new LinkedHashSet<>();

        int hashCode(Node node) {
            int hashCode = 0x0;
            if (node instanceof MappingNode mappingNode) {
                for (NodeTuple tuple : mappingNode.getValue()) {
                    hashCode ^= hashCode(tuple.getKeyNode());
                    hashCode ^= hashCode(tuple.getValueNode());
                }
            } else if (node instanceof ScalarNode scalarNode) {
                hashCode ^= scalarNode.getValue().hashCode();
            } else if (node instanceof SequenceNode sequenceNode) {
                for (Node seq : sequenceNode.getValue()) {
                    hashCode ^= hashCode(seq);
                }
            } else if (node instanceof AnchorNode anchorNode) {
                hashCode ^= anchorNode.getNodeId().toString().hashCode();
            } else {
                throw new UnsupportedOperationException();
            }

            return hashCode;
        }

        @Override
        public String nextAnchor(Node node) {
            long hashCode = (hashCode(node) & 0xFFFFFFFFL);
            while (nodeIds.contains(hashCode)) {
                hashCode++;
            }
            String type = node.getNodeId().toString();
            return type + hashCode;
        }
    }

}
