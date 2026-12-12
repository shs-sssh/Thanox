package github.tornaco.android.thanos.services.patch.common

import util.XposedHelpers

/**
 * Port of Thanox patch-common LocalServices.
 *
 * The helper enumerates SystemServiceManager.mServices, because Android's
 * lifecycle objects are not always registered as LocalServices themselves.
 */
class LocalServices(private val classLoader: ClassLoader) {

    fun getServices(): List<Any> {
        val managerClass = SystemServiceManagerHelper.systemServiceManagerClass(classLoader)
        val manager = LocalServicesHelper.getService(managerClass, classLoader)
            ?: return emptyList()
        val services = XposedHelpers.getObjectField(manager, "mServices") as? Iterable<*>
            ?: return emptyList()
        return services.filterNotNull()
    }

    fun getService(serviceClass: Class<*>): Any? =
        getServices().firstOrNull { serviceClass == it.javaClass }

    fun allServices(consumer: (Any) -> Unit) {
        getServices().forEach(consumer)
    }
}
