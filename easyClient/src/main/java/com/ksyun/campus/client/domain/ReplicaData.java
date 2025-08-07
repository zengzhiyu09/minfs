package com.ksyun.campus.client.domain;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
/**
 * 代表一个数据块的【单个副本】的信息。
 * 一个完整的数据块通常由多个这样的副本组成，分布在不同的 DataServer 上。
 */

public class ReplicaData {
    public String id;
    public String dsNode;//格式为ip:port
    public String path;

    @Override
    public String toString() {
        return "ReplicaData{" +
                "id='" + id + '\'' +
                ", dsNode='" + dsNode + '\'' +
                ", path='" + path + '\'' +
                '}';
    }
}
