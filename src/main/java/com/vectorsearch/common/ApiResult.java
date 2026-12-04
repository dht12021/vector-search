package com.vectorsearch.common;

/**
 * 统一响应体。
 *
 * <p>约定：code = 0 表示成功，非 0 表示业务失败；msg 为提示信息；data 为业务数据。</p>
 *
 * @param <T> 业务数据类型
 */
public class ApiResult<T> {

    /** 成功状态码 */
    public static final int CODE_SUCCESS = 0;
    /** 通用失败状态码 */
    public static final int CODE_FAIL = 1;

    private int code;
    private String msg;
    private T data;

    public ApiResult() {
    }

    public ApiResult(int code, String msg, T data) {
        this.code = code;
        this.msg = msg;
        this.data = data;
    }

    /**
     * 构造成功响应。
     *
     * @param data 业务数据
     * @return 成功响应体
     */
    public static <T> ApiResult<T> ok(T data) {
        return new ApiResult<>(CODE_SUCCESS, "ok", data);
    }

    /**
     * 构造失败响应。
     *
     * @param msg 失败原因
     * @return 失败响应体
     */
    public static <T> ApiResult<T> fail(String msg) {
        return new ApiResult<>(CODE_FAIL, msg, null);
    }

    public int getCode() {
        return code;
    }

    public void setCode(int code) {
        this.code = code;
    }

    public String getMsg() {
        return msg;
    }

    public void setMsg(String msg) {
        this.msg = msg;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }
}
