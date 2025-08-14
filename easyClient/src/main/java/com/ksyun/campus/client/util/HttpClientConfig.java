package com.ksyun.campus.client.util;

import lombok.Data;

/**
 * 定义了一个配置类，用来封装创建HttpClient所需的所有参数，如超时时间、连接数、重试次数等
 */
@Data
public class HttpClientConfig {
	private int socketSendBufferSizeHint = 8192;
	private int socketReceiveBufferSizeHint = 8192;
	private int maxConnectionsPerRoute = 5000;
	/**
	 * socket超时时间，单位毫秒
	 */
	private int socketTimeOut = 50000;
	/**
	 * 连接超时时间，单位毫秒
	 */
	private int connectionTimeOut = 50000;
	private int connectionTTL = -1;
	/**
	 *httpclient 最大连接数
	 */
	private int maxConnections = 1000;
	/**
	 * httpclient 重试次数
	 */
	private int maxRetry = 2;

}
