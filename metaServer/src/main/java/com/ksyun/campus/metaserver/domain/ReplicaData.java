package com.ksyun.campus.metaserver.domain;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@AllArgsConstructor
@NoArgsConstructor
@Data
public class ReplicaData {
    public String id;
    public String dsNode;
    public String path;

}
