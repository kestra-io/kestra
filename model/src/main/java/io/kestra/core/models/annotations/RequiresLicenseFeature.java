package io.kestra.core.models.annotations;

import java.lang.annotation.*;

import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * Names the Enterprise Edition licence feature a plugin class needs: the Enterprise plugin registry hides the annotated
 * class, and every subclass, unless the licence enables that feature. A feature id the registry does not know also
 * hides the class, so that a typo or a feature newer than the server never unlocks it. The open-source edition ignores
 * this annotation.
 */
@Documented
@Inherited
@Retention(RUNTIME)
@Target(ElementType.TYPE)
public @interface RequiresLicenseFeature {
    /**
     * @return the id of the licence feature, such as {@code infrastructureTenants}
     */
    String value();
}
