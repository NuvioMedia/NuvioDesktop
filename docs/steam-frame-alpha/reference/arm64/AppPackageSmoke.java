import com.nuvio.app.features.plugins.DesktopQuickJsLibraryKt;
import com.nuvio.app.features.player.desktop.NativePlayerBridge;
import com.dokar.quickjs.QuickJs;
import kotlinx.coroutines.Dispatchers;
import org.jetbrains.skiko.Library;
class AppPackageSmoke {
  public static void main(String[] args) throws Exception {
    if (!System.getProperty("os.arch").equals("aarch64")) throw new IllegalStateException("Not ARM64");
    Class.forName("com.nuvio.app.MainKt", false, AppPackageSmoke.class.getClassLoader());
    System.out.println("Nuvio application entrypoint found on ARM64 JDK");
    DesktopQuickJsLibraryKt.configureDesktopQuickJsLibrary();
    try (QuickJs qjs = QuickJs.Companion.create(Dispatchers.getDefault())) {
      System.out.println("Nuvio QuickJS native dependency works: " + qjs.getVersion());
    }
    NativePlayerBridge.INSTANCE.ensureLoaded();
    System.out.println("Actual Nuvio native bridge loader works on ARM64");
    Library.INSTANCE.load();
    System.out.println("ARM64 Skiko loaded from packaged resources");
  }
}
