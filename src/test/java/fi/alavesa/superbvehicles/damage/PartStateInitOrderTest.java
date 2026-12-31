package fi.alavesa.superbvehicles.damage;

import fi.alavesa.superbvehicles.SuperbVehiclesPlugin;
import fi.alavesa.superbvehicles.core.Vehicle;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 0.9.0 regression: Vehicle creates its VehiclePartState in a FIELD INITIALIZER, i.e. before the constructor body has
 * assigned Vehicle.plugin. VehiclePartState copied v.plugin at that moment (null) and every spawn died with an NPE in
 * rigBound. It must not keep a copy of the plugin: it has to read it from the vehicle when it is used.
 */
class PartStateInitOrderTest {
    @Test void doesNotCaptureThePluginWhenConstructed() throws Exception {
        for (Field f : VehiclePartState.class.getDeclaredFields()) assertNotEquals(SuperbVehiclesPlugin.class, f.getType(), "field " + f.getName() + " would be null for a Vehicle still being constructed");
        Field u = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        u.setAccessible(true);
        Object unsafe = u.get(null);
        Vehicle half = (Vehicle) unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, Vehicle.class);   // a Vehicle whose constructor has not run: plugin == null
        assertNull(half.plugin);
        assertDoesNotThrow(() -> new VehiclePartState(half));
    }
}
