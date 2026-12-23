package com.hx.mcpsidecar.mock;

/**
 * 需要按运行时条件生成 mock 数据的工具类实现此接口。
 *
 * <p>{@link MockDataAspect} 在命中 mock 后会优先调用 {@link #dynamicMockData}，
 * 返回 {@code null} 时再回退到 {@code mock/platform/<类名>.json} 里的静态数据。</p>
 */
public interface DynamicMockData {

    /**
     * 生成动态 mock 数据。
     *
     * @param key   mock 键（通常是方法名）
     * @param args  被拦截方法的入参，可能为 {@code null}
     * @return 可直接作为工具返回值的数据文本；返回 {@code null} 表示使用静态 mock 文件
     */
    String dynamicMockData(String key, Object[] args);
}
