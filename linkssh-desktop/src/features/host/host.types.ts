/** 主机列表的配置展示数据，不包含运行会话状态。 */
export interface HostItem {
    /** 后端主机配置 UUID。 */
    id: string;
    /** 用户设置的显示名称。 */
    name: string;
    /** 已包含端口的展示地址。 */
    address: string;
    /** SSH 登录用户名。 */
    username: string;
}

/** 主机配置的展示分组。 */
export interface HostGroup {
    id: string;
    name: string;
    hosts: HostItem[];
}
