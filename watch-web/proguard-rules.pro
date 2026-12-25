# 内核用 snakeyaml 读配置文件：桌面 Java 才有的类用不到，配置类靠反射填写，不能改名
-dontwarn java.beans.**
-keep class org.yaml.snakeyaml.** { *; }
-keep class org.mozilla.gecko.util.DebugConfig { *; }
