package org.javaup.exception;


import lombok.Data;
import lombok.EqualsAndHashCode;
import org.javaup.enums.BaseCode;

/**
 * @description: 业务异常
 * @author: 阿星不是程序员
 **/
@EqualsAndHashCode(callSuper = true)
@Data
public class XyqgFrameException extends BaseException {

	private Integer code;

	private String message;

	public XyqgFrameException() {
		super();
	}

	public XyqgFrameException(String message) {
		super(message);
		this.message = message;
	}

	public XyqgFrameException(Integer code, String message) {
		super(message);
		this.code = code;
		this.message = message;
	}

	public XyqgFrameException(BaseCode baseCode) {
		super(baseCode.getMsg());
		this.code = baseCode.getCode();
		this.message = baseCode.getMsg();
	}

	public XyqgFrameException(Throwable cause) {
		super(cause);
	}

	public XyqgFrameException(String message, Throwable cause) {
		super(message, cause);
		this.message = message;
	}
}
