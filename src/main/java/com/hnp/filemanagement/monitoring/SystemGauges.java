package com.hnp.filemanagement.monitoring;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The numbers of the checks as metrics (roadmap 13.8): what the last look found, so that reading the metrics asks
 * neither the database nor a disk. A number its check no longer gives is {@code NaN}, not its last value.
 */
@Component
public class SystemGauges {

    private static final String PREFIX = "filemanagement.";

    private record Name(String name, String part) {
    }

    private final MeterRegistry registry;
    private final Map<Name, AtomicReference<Double>> values = new ConcurrentHashMap<>();
    private final Map<String, List<Name>> given = new ConcurrentHashMap<>();

    public SystemGauges(MeterRegistry registry) {
        this.registry = registry;
    }

    /** Replaces the numbers of this source - a check - by these. */
    public void publish(String source, Collection<CheckResult.Measure> measures) {
        List<Name> names = measures.stream().map(m -> new Name(PREFIX + m.name(), m.part())).toList();
        for (Name old : given.getOrDefault(source, List.of())) {
            if (!names.contains(old)) {
                values.get(old).set(Double.NaN);
            }
        }
        given.put(source, names);
        for (CheckResult.Measure measure : measures) {
            values.computeIfAbsent(new Name(PREFIX + measure.name(), measure.part()), this::register).set(measure.value());
        }
    }

    private AtomicReference<Double> register(Name name) {
        AtomicReference<Double> value = new AtomicReference<>(Double.NaN);
        Gauge.builder(name.name(), value, AtomicReference::get)
                .tags(name.part() == null ? Tags.empty() : Tags.of("part", name.part())).register(registry);
        return value;
    }
}
