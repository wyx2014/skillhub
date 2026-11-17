package com.tpcoworkhub.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.UsersMapper;
import com.tpcoworkhub.service.UsersService;
import org.springframework.stereotype.Service;

@Service
public class UsersServiceImpl extends ServiceImpl<UsersMapper, Users> implements UsersService {

    @Override
    public Users login(String username, String passwordHash) {
        LambdaQueryWrapper<Users> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Users::getUsername, username)
                    .eq(Users::getPasswordHash, passwordHash);
        return getOne(queryWrapper);
    }
}
