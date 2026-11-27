package com.argutus.companies.hook;

import com.argutus.companies.model.Company;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Map;
import java.util.logging.Logger;

/**
 * BlueMap HQ markers (SPEC section 11). Reflective hook into the
 * BlueMap Bukkit API - no compile-time dependency, same pattern as
 * ArgutusFactions' BlueMapHook. One POI marker per company HQ in a
 * "Company HQs" marker set. If BlueMap is absent or its API shape
 * differs, the hook disables itself with a single warning.
 */
public final class BlueMapHook {

    private final Logger logger;
    private boolean resolved;
    private boolean ok;
    private Object blueMapApi;
    private Method getWorldsMethod;
    private Method worldGetMapsMethod;
    private Method mapGetMarkerSetsMethod;
    private Method markerSetGetMarkersMethod;
    private Constructor<?> markerSetCtor;
    private Constructor<?> poiMarkerCtor;
    private Constructor<?> vector3dCtor;

    public BlueMapHook(Logger logger) {
        this.logger = logger;
    }

    private boolean resolve() {
        if (resolved) {
            return ok;
        }
        resolved = true;
        try {
            Plugin plugin = Bukkit.getPluginManager().getPlugin("BlueMap");
            if (plugin == null) {
                logger.info("BlueMap not present - HQ markers off.");
                return false;
            }
            Class<?> apiClass = Class.forName("de.bluecolored.bluemap.api.BlueMapAPI");
            Object optional = apiClass.getMethod("getInstance").invoke(null);
            if (optional instanceof java.util.Optional<?> opt && opt.isPresent()) {
                blueMapApi = opt.get();
            } else {
                logger.info("BlueMap API not ready yet - HQ markers will retry on refresh.");
                resolved = false;
                return false;
            }
            getWorldsMethod = apiClass.getMethod("getWorlds");
            Class<?> worldClass = Class.forName("de.bluecolored.bluemap.api.BlueMapWorld");
            worldGetMapsMethod = worldClass.getMethod("getMaps");
            Class<?> mapClass = Class.forName("de.bluecolored.bluemap.api.BlueMapMap");
            mapGetMarkerSetsMethod = mapClass.getMethod("getMarkerSets");
            Class<?> markerSetClass = Class.forName("de.bluecolored.bluemap.api.markers.MarkerSet");
            markerSetCtor = markerSetClass.getConstructor(String.class);
            markerSetGetMarkersMethod = markerSetClass.getMethod("getMarkers");
            Class<?> poiClass = Class.forName("de.bluecolored.bluemap.api.markers.POIMarker");
            Class<?> vectorClass = Class.forName("com.flowpowered.math.vector.Vector3d");
            vector3dCtor = vectorClass.getConstructor(double.class, double.class, double.class);
            poiMarkerCtor = poiClass.getConstructor(String.class, vectorClass);
            ok = true;
            logger.info("BlueMap hooked - company HQ markers live.");
            return true;
        } catch (ReflectiveOperationException e) {
            logger.warning("BlueMap hook failed (" + e.getMessage() + ") - HQ markers off.");
            ok = false;
            return false;
        }
    }

    public boolean available() {
        return resolve();
    }

    /** Rebuild all HQ markers from live state. */
    @SuppressWarnings("unchecked")
    public synchronized void refresh(Collection<Company> companies) {
        if (!resolve()) {
            return;
        }
        try {
            Collection<?> worlds = (Collection<?>) getWorldsMethod.invoke(blueMapApi);
            for (Object world : worlds) {
                Collection<?> maps = (Collection<?>) worldGetMapsMethod.invoke(world);
                for (Object map : maps) {
                    Map<String, Object> sets = (Map<String, Object>) mapGetMarkerSetsMethod.invoke(map);
                    Object hqSet = markerSetCtor.newInstance("Company HQs");
                    Map<String, Object> markers = (Map<String, Object>) markerSetGetMarkersMethod.invoke(hqSet);
                    for (Company co : companies) {
                        if (co.hqKey() == null) {
                            continue;
                        }
                        String[] parts = co.hqKey().split(":");
                        if (parts.length != 3) {
                            continue;
                        }
                        int cx = Integer.parseInt(parts[1]);
                        int cz = Integer.parseInt(parts[2]);
                        double y = co.hasHome() && parts[0].equals(co.homeWorld()) ? co.homeY() : 70.0;
                        Object pos = vector3dCtor.newInstance(cx * 16.0 + 8, y, cz * 16.0 + 8);
                        Object marker = poiMarkerCtor.newInstance("🏢 " + co.name(), pos);
                        markers.put("hq-" + co.id(), marker);
                    }
                    sets.put("argutus-companies", hqSet);
                }
            }
        } catch (ReflectiveOperationException | NumberFormatException e) {
            logger.warning("BlueMap HQ refresh failed (" + e.getMessage() + ") - disabling markers.");
            ok = false;
        }
    }
}
