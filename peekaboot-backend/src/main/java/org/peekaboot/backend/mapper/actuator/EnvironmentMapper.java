package org.peekaboot.backend.mapper.actuator;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.peekaboot.backend.actuator.parsed.EnvResponse;
import org.peekaboot.backend.domain.environment.EnvironmentInfo;
import org.peekaboot.backend.domain.property.Property;
import org.peekaboot.backend.domain.property.PropertyGroup;
import org.peekaboot.backend.masking.HostIdentity;
import org.peekaboot.backend.masking.MaskingEngine;

public class EnvironmentMapper {

    private final MaskingEngine maskingEngine;
    private final boolean hostDetailsShown;

    public EnvironmentMapper(MaskingEngine maskingEngine, boolean hostDetailsShown) {
        this.maskingEngine = maskingEngine;
        this.hostDetailsShown = hostDetailsShown;
    }

    public EnvironmentInfo map(EnvResponse env, boolean unmask) {
        if (env == null) {
            return new EnvironmentInfo(List.of(), List.of());
        }

        return new EnvironmentInfo(env.activeProfiles(), extractPropertySources(env, unmask));
    }

    private List<PropertyGroup> extractPropertySources(EnvResponse env, boolean unmask) {
        List<PropertyGroup> result = new ArrayList<>();
        for (EnvResponse.PropertySource source : env.propertySources()) {
            String name = source.name() != null ? source.name() : "unknown";
            List<Property> properties = extractProperties(source, unmask);
            result.add(new PropertyGroup(name, properties));
        }
        return result;
    }

    private List<Property> extractProperties(EnvResponse.PropertySource source, boolean unmask) {
        List<Property> result = new ArrayList<>();
        for (Map.Entry<String, EnvResponse.PropertyValueDescriptor> entry :
                source.properties().entrySet()) {
            String key = entry.getKey();
            EnvResponse.PropertyValueDescriptor pv = entry.getValue();
            String value = pv.value() != null ? pv.value().toString() : null;
            result.add(new Property(key, served(key, value, unmask)));
        }
        return result;
    }

    /** A hidden host identity is masked like a secret, so only an allowed unmask reveals it. */
    private String served(String key, String value, boolean unmask) {
        if (!hostDetailsShown && !unmask && value != null && HostIdentity.isIdentityKey(key)) {
            return MaskingEngine.MASK_LITERAL;
        }
        return maskingEngine.maskProperty(key, value, unmask);
    }
}
