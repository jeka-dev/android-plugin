package _dev;

import dev.jeka.core.tool.JkDep;
import dev.jeka.core.tool.JkJekaVersionRanges;
import dev.jeka.core.tool.JkPostInit;
import dev.jeka.core.tool.KBean;
import dev.jeka.core.tool.builtins.base.BaseKBean;

@JkDep("org.junit.jupiter:junit-jupiter:6.1.3")
class Custom extends KBean {

    @JkPostInit
    private void postInit(BaseKBean baseKBean) {
        // getManifest() returns a new manifest at each call: the range must be added by a customizer to reach the jar.
        baseKBean.manifestCustomizers.append(JkJekaVersionRanges.manifestCustomizer(
                "0.11.80",
                "https://raw.githubusercontent.com/jeka-dev/android-plugin/main/breaking_versions.txt"));
    }

}
