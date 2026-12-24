# Glance 1.1.1 通过反射调用无参构造器，其默认规则只保留回调类。
-keep class com.dawncourse.feature.widget.SelectWidgetDayAction {
    public <init>();
}
